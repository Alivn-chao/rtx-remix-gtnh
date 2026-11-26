package com.nvidia.rtxremix.gtnh.client;

import com.gtnewhorizons.angelica.api.tesr.TesrMaterial;
import com.gtnewhorizons.angelica.glsm.GLSMEnable;
import com.gtnewhorizons.angelica.glsm.GLSMTextures;
import com.gtnewhorizons.angelica.rendering.tesr.TemplateBuffer;
import com.nvidia.rtxremix.core.CapturedEntityGeometry;
import com.nvidia.rtxremix.core.EntitySurface;
import com.nvidia.rtxremix.core.MeshUploader.Topology;
import com.nvidia.rtxremix.core.SceneCamera;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.ResourceLocation;
import org.joml.Matrix4fc;

import java.util.WeakHashMap;

import static com.nvidia.rtxremix.gtnh.client.WorldEntityCapture.colorByte;
import static org.lwjgl.opengl.GL11.GL_POLYGON_OFFSET_FILL;
import static org.lwjgl.opengl.GL11.GL_STENCIL_TEST;

/** Imports Angelica's replayed TESR templates while the dispatcher's tile and transforms are active. */
final class AngelicaTesrCapture {
    private static final int MAX_TEMPLATE_COPIES = 128;
    private final WeakHashMap<TemplateBuffer, TintedTemplate> templates = new WeakHashMap<>();
    private final WorldEntityCapture entities;
    private final WorldCamera source;
    private final SceneCamera camera;

    AngelicaTesrCapture(WorldEntityCapture entities, WorldCamera source, SceneCamera camera) {
        this.entities = entities;
        this.source = source;
        this.camera = camera;
    }

    void capture(TileEntity owner, Object hostTemplate, ResourceLocation texture, Object hostMaterial,
            boolean usesTextureMatrix) {
        if (!(hostTemplate instanceof TemplateBuffer template) || !(hostMaterial instanceof TesrMaterial material)
                || texture == null || material.special() != TesrMaterial.SpecialRender.NONE || material.shader() != null
                || material.isDepthEqual() || material.isDepthOnly()) return;
        boolean blended = material.transparency() == TesrMaterial.Transparency.TRANSLUCENT;
        if (!blended && (material.transparency() != TesrMaterial.Transparency.OPAQUE || material.isNoDepthWrite())) return;
        if (!entities.acceptsCachedTesr(blended) || GLSMEnable.glIsEnabled(GL_STENCIL_TEST)
                || GLSMEnable.glIsEnabled(GL_POLYGON_OFFSET_FILL)) return;
        var topology = WorldEntityCapture.topology(template.drawMode);
        if (topology == null || !Float.isFinite(material.cutoutAlpha())) return;

        int tint = material.hasColor()
                ? colorByte(material.colorAlpha()) << 24 | colorByte(material.colorBlue()) << 16
                        | colorByte(material.colorGreen()) << 8 | colorByte(material.colorRed())
                : WorldEntityCapture.currentColor(true);
        Matrix4fc matrix = usesTextureMatrix ? GLSMTextures.getTextures().getTextureUnitMatrix(0) : null;
        if (matrix != null && (matrix.properties() & Matrix4fc.PROPERTY_IDENTITY) != 0) matrix = null;
        var geometry = geometry(template, topology, tint, matrix);
        if (geometry == null) return;
        var surface = new EntitySurface(material.cutoutAlpha() > 0f ? colorByte(material.cutoutAlpha()) : -1, blended);
        entities.captureCachedTesr(owner, texture, surface, geometry, source, camera);
    }

    private CapturedEntityGeometry geometry(TemplateBuffer template, Topology topology, int tint,
            Matrix4fc textureMatrix) {
        var cached = textureMatrix == null ? templates.get(template) : null;
        if (cached != null && cached.tint() == tint) return cached.geometry();
        var vertices = LegacyEntityVertices.decodeTemplate(template.data, template.vertexCount, topology, tint,
                textureMatrix);
        var geometry = vertices == null ? null : new CapturedEntityGeometry(vertices, topology);
        if (textureMatrix == null && (cached != null || templates.size() < MAX_TEMPLATE_COPIES)) {
            templates.put(template, new TintedTemplate(tint, geometry));
        }
        return geometry;
    }

    private record TintedTemplate(int tint, CapturedEntityGeometry geometry) {}
}
