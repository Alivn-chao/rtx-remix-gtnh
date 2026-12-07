package com.nvidia.rtxremix.gtnh.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.nvidia.rtxremix.gtnh.client.RemixClient;
import com.nvidia.rtxremix.gtnh.terrain.CeleritasOffFrustumScheduler;
import com.nvidia.rtxremix.gtnh.terrain.CeleritasOffFrustumScheduler.SectionInspector;
import com.nvidia.rtxremix.gtnh.terrain.CeleritasOffFrustumScheduler.UpdateKind;
import com.nvidia.rtxremix.gtnh.terrain.CeleritasTerrainBuild;
import it.unimi.dsi.fastutil.longs.Long2ReferenceMap;
import org.embeddedt.embeddium.impl.render.chunk.ChunkUpdateType;
import org.embeddedt.embeddium.impl.render.chunk.RenderSection;
import org.embeddedt.embeddium.impl.render.chunk.RenderSectionManager;
import org.embeddedt.embeddium.impl.render.chunk.compile.executor.ChunkBuilder;
import org.embeddedt.embeddium.impl.render.chunk.compile.executor.ChunkJobCollector;
import org.embeddedt.embeddium.impl.render.chunk.compile.executor.ChunkJobTyped;
import org.embeddedt.embeddium.impl.render.chunk.compile.tasks.ChunkBuilderSortTask;
import org.embeddedt.embeddium.impl.render.chunk.compile.tasks.ChunkBuilderTask;
import org.embeddedt.embeddium.impl.render.chunk.lists.RenderListManager;
import org.embeddedt.embeddium.impl.util.PositionUtil;
import org.joml.Vector3ic;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;
import java.util.function.Consumer;

@Pseudo
@Mixin(targets = "org.embeddedt.embeddium.impl.render.chunk.RenderSectionManager", remap = false)
public abstract class CeleritasOffFrustumMixin {
    @Unique
    private static final SectionInspector<RenderSection> REMIX_GTNH_SECTION_INSPECTOR =
            new SectionInspector<>() {
                @Override
                public boolean isDisposed(RenderSection section) {
                    return section.isDisposed();
                }

                @Override
                public boolean isBuildInFlight(RenderSection section) {
                    return section.getBuildCancellationToken() != null;
                }

                @Override
                public UpdateKind pendingBuildKind(RenderSection section) {
                    ChunkUpdateType pending = section.getPendingUpdate();
                    if (pending == ChunkUpdateType.REBUILD) return UpdateKind.REBUILD;
                    if (pending == ChunkUpdateType.INITIAL_BUILD) return UpdateKind.INITIAL_BUILD;
                    return null;
                }

                @Override
                public long squaredDistanceFromBlockCenter(RenderSection section, int cameraBlockX,
                        int cameraBlockY, int cameraBlockZ) {
                    return (long) section.getSquaredDistanceFromBlockCenter(cameraBlockX, cameraBlockY, cameraBlockZ);
                }

                @Override
                public long positionKey(RenderSection section) {
                    return PositionUtil.packSection(section.getChunkX(), section.getChunkY(), section.getChunkZ());
                }
            };

    @Shadow @Final private ChunkBuilder builder;
    @Shadow @Final private Long2ReferenceMap<RenderSection> sectionByPosition;
    @Shadow @Final private int renderDistance;
    @Shadow @Final private int minSection;
    @Shadow @Final private int maxSection;
    @Shadow protected Vector3ic cameraBlockPosition;

    @Shadow public abstract boolean isInShadowPass();
    @Shadow public abstract boolean isSectionVisible(int x, int y, int z);
    @Shadow private RenderListManager getCurrentRenderListManager() { throw new AssertionError(); }
    @Shadow private void submitRebuildTasks(ChunkJobCollector collector, ChunkUpdateType type) { throw new AssertionError(); }

    @Unique
    private final CeleritasOffFrustumScheduler<RenderSection> remixGtnh$offFrustum =
            CeleritasOffFrustumScheduler.createDefault();
    @Unique private boolean remixGtnh$submittingOffFrustum;

    @Inject(method = "createSortTask", at = @At("HEAD"), cancellable = true, require = 0)
    private void remixGtnh$skipOwnedTranslucentSort(RenderSection section, int frame,
            CallbackInfoReturnable<ChunkBuilderSortTask> cir) {
        if (!this.isInShadowPass() && section instanceof CeleritasTerrainBuild version
                && RemixClient.shouldSkipTranslucentSort(section.getOriginX(), section.getOriginY(),
                        section.getOriginZ(), section, version.remixGtnh$meshVersion())) {
            cir.setReturnValue(null);
        }
    }

    @Inject(method = "updateChunks", at = @At("HEAD"), require = 0)
    private void remixGtnh$beginOffFrustumFrame(boolean updateImmediately, CallbackInfo ci) {
        this.remixGtnh$offFrustum.beginFrame(updateImmediately);
    }

    @Inject(method = "updateChunks", at = @At("RETURN"), require = 0)
    private void remixGtnh$endOffFrustumFrame(boolean updateImmediately, CallbackInfo ci) {
        this.remixGtnh$offFrustum.endFrame();
    }

    @WrapOperation(method = "updateChunks", at = @At(value = "INVOKE",
            target = "Lorg/embeddedt/embeddium/impl/render/chunk/RenderSectionManager;rebuildListHasUpdates()Z"),
            require = 0)
    private boolean remixGtnh$checkOffFrustumWhenVisibleEmpty(RenderSectionManager instance, Operation<Boolean> original) {
        if (original.call(instance)) {
            return true;
        }
        Vector3ic camera = this.cameraBlockPosition;
        return this.remixGtnh$offFrustum.prepareWhenVisibleQueuesEmpty(
                this.isInShadowPass(),
                RemixClient.wantsOffFrustumTerrainCapture(),
                this.builder.getSchedulingBudget(),
                camera != null,
                camera != null ? camera.x() : 0,
                camera != null ? camera.y() : 0,
                camera != null ? camera.z() : 0,
                this.renderDistance,
                this.minSection,
                this.maxSection,
                this::remixGtnh$findLoadedSection,
                REMIX_GTNH_SECTION_INSPECTOR);
    }

    @WrapOperation(method = "updateChunks", at = @At(value = "INVOKE",
            target = "Lorg/embeddedt/embeddium/impl/render/chunk/RenderSectionManager;submitRebuildTasks(Lorg/embeddedt/embeddium/impl/render/chunk/compile/executor/ChunkJobCollector;Lorg/embeddedt/embeddium/impl/render/chunk/ChunkUpdateType;)V"),
            require = 0)
    private void remixGtnh$afterVisibleInitialBuild(RenderSectionManager instance, ChunkJobCollector collector,
            ChunkUpdateType type, Operation<Void> original) {
        original.call(instance, collector, type);
        if (type != ChunkUpdateType.INITIAL_BUILD) {
            return;
        }
        Vector3ic camera = this.cameraBlockPosition;
        this.remixGtnh$offFrustum.afterVisibleInitialBuild(
                this.isInShadowPass(),
                RemixClient.wantsOffFrustumTerrainCapture(),
                camera != null,
                camera != null ? camera.x() : 0,
                camera != null ? camera.y() : 0,
                camera != null ? camera.z() : 0,
                this.renderDistance,
                this.minSection,
                this.maxSection,
                this::remixGtnh$findLoadedSection,
                REMIX_GTNH_SECTION_INSPECTOR,
                collector::canOffer,
                (kind, candidates) -> this.remixGtnh$dispatchOffFrustum(collector, kind, candidates));
    }

    @WrapOperation(method = "submitRebuildTasks", at = @At(value = "INVOKE",
            target = "Lorg/embeddedt/embeddium/impl/render/chunk/compile/executor/ChunkBuilder;scheduleTask(Lorg/embeddedt/embeddium/impl/render/chunk/compile/tasks/ChunkBuilderTask;ZJLjava/util/function/Consumer;)Lorg/embeddedt/embeddium/impl/render/chunk/compile/executor/ChunkJobTyped;"),
            require = 1)
    private ChunkJobTyped<?, ?> remixGtnh$prioritizeVisibleMeshJobs(ChunkBuilder builder, ChunkBuilderTask<?> task,
            boolean important, long priority, Consumer<?> callback, Operation<ChunkJobTyped<?, ?>> original) {
        if (this.remixGtnh$submittingOffFrustum && !important) {
            priority = CeleritasOffFrustumScheduler.supplementalPriority(priority);
        }
        return original.call(builder, task, important, priority, callback);
    }

    @Unique
    private RenderSection remixGtnh$findLoadedSection(int sectionX, int sectionY, int sectionZ) {
        if (this.isSectionVisible(sectionX, sectionY, sectionZ)) {
            return null;
        }
        return this.sectionByPosition.get(PositionUtil.packSection(sectionX, sectionY, sectionZ));
    }

    @Unique
    private void remixGtnh$dispatchOffFrustum(ChunkJobCollector collector, UpdateKind kind, List<RenderSection> candidates) {
        ChunkUpdateType type = kind == UpdateKind.REBUILD
                ? ChunkUpdateType.REBUILD
                : ChunkUpdateType.INITIAL_BUILD;
        var queue = this.getCurrentRenderListManager()
                .getRebuildLists()
                .byUpdateType()
                .get(type);
        if (queue == null || !queue.isEmpty()) {
            return;
        }
        try {
            for (int i = 0; i < candidates.size(); i++) {
                RenderSection section = candidates.get(i);
                if (!section.isDisposed()
                        && section.getBuildCancellationToken() == null
                        && section.getPendingUpdate() == type) {
                    queue.add(section);
                }
            }
            if (!queue.isEmpty()) {
                this.remixGtnh$submittingOffFrustum = true;
                this.submitRebuildTasks(collector, type);
            }
        } finally {
            this.remixGtnh$submittingOffFrustum = false;
            queue.clear();
        }
    }
}
