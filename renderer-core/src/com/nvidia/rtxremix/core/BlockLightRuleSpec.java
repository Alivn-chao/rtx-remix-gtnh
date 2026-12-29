/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;

/**
 * Pure-Java data model, power math, and dependency-free JSON parser for external
 * block light rules ({@code config/rtxremixgtnh/block_lights/*.json}), matching
 * upstream NVIDIA Community Edition {@code BlockLightRuleManager} schema with
 * Minecraft 1.7.10 metadata matching extensions.
 */
public final class BlockLightRuleSpec {
    public static final float RADIANCE_PER_LIGHT_LEVEL = 5.0f;
    public static final float DEFAULT_RADIUS = 0.20f;
    public static final float DEFAULT_VOLUMETRIC_SCALE = 0.5f;

    public enum Shape { SPHERE, CYLINDER, RECT, DISK }
    public enum PositionType { CENTROID, OFFSET, FACING_OFFSET }
    public enum VectorRef { LITERAL, FACING, FACING_OPPOSITE, FACING_AXIS }

    public record VecSpec(VectorRef ref, float x, float y, float z) {
        public static VecSpec literal(float x, float y, float z) {
            float len = (float) Math.sqrt(x * x + y * y + z * z);
            if (!Float.isFinite(len) || len < 1e-6f) {
                throw new IllegalArgumentException("Light vector cannot be zero");
            }
            return new VecSpec(VectorRef.LITERAL, x / len, y / len, z / len);
        }
    }

    public record PositionSpec(PositionType type, float x, float y, float z, float scale) {
        public static final PositionSpec CENTROID = new PositionSpec(PositionType.CENTROID, 0.5f, 0.5f, 0.5f, 1.0f);
    }

    public record ShapingSpec(VecSpec direction, float coneAngleDegrees, float coneSoftness, float focusExponent) {}

    public record BlockMatcher(String blockId, int minMeta, int maxMeta) {
        public boolean matchesMeta(int meta) {
            return minMeta < 0 || (meta >= minMeta && meta <= maxMeta);
        }
    }

    public record Condition(int[] metas, int metaMask, int metaValue, Map<String, String> properties) {
        public static final Condition ALWAYS = new Condition(null, -1, -1, Map.of());

        public boolean matches(int meta, String facingName, boolean lit) {
            if (metas != null && metas.length > 0) {
                boolean found = false;
                for (int m : metas) {
                    if (m == meta) { found = true; break; }
                }
                if (!found) return false;
            }
            if (metaMask >= 0 && (meta & metaMask) != metaValue) return false;
            if (!properties.isEmpty()) {
                for (var entry : properties.entrySet()) {
                    String k = entry.getKey().toLowerCase(Locale.ROOT);
                    String expected = entry.getValue().toLowerCase(Locale.ROOT);
                    if ("lit".equals(k) && Boolean.parseBoolean(expected) != lit) return false;
                    if ("facing".equals(k) && (facingName == null || !expected.equals(facingName))) return false;
                }
            }
            return true;
        }
    }

    public record LightEntry(
            Shape shape,
            PositionSpec position,
            boolean hasColor, float colorR, float colorG, float colorB,
            boolean hasIntensity, float intensity,
            float volumetricRadianceScale,
            float radius,
            VecSpec axis, float axisLength,
            VecSpec xAxis, float xSize,
            VecSpec yAxis, float ySize,
            VecSpec direction,
            ShapingSpec shaping,
            String category) {

        public float surfaceArea() {
            return switch (shape) {
                case SPHERE -> (float) (4.0 * Math.PI * radius * radius);
                case CYLINDER -> (float) (2.0 * Math.PI * radius * axisLength);
                case RECT -> xSize * ySize;
                case DISK -> (float) (Math.PI * xSize * ySize);
            };
        }

        public float effectiveRadiance(int blockLightLevel) {
            return hasIntensity ? intensity : Math.max(1, blockLightLevel) * RADIANCE_PER_LIGHT_LEVEL;
        }
    }

    public record Rule(String id, List<BlockMatcher> blocks, Condition condition, List<LightEntry> lights) {}

    private BlockLightRuleSpec() {}

    public static float luminance(float r, float g, float b) {
        return 0.2126f * r + 0.7152f * g + 0.0722f * b;
    }

    public static float torchReferencePower() {
        float r = 0.08f;
        float area = (float) (4.0 * Math.PI * r * r);
        float intensity = 14f * RADIANCE_PER_LIGHT_LEVEL * 3.0f * 7.5f;
        return area * (float) Math.PI * luminance(intensity * 1.0f, intensity * 0.35f, intensity * 0.1f);
    }

    public static float torchMatchedIntensity(int level, float area) {
        return torchReferencePower() * (Math.max(1, level) / 14.0f) / (Math.max(1e-5f, area) * (float) Math.PI);
    }

    /** Loads and merges all {@code *.json} rule files in {@code directory} in sorted order. */
    public static List<Rule> loadDirectory(Path directory, BiConsumer<String, String> onError) {
        if (directory == null || !Files.isDirectory(directory)) return List.of();
        Map<String, Rule> byId = new LinkedHashMap<>();
        List<Path> files = new ArrayList<>();
        try (var stream = Files.list(directory)) {
            stream.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json"))
                    .sorted(Comparator.comparing(p -> p.getFileName().toString().toLowerCase(Locale.ROOT)))
                    .forEach(files::add);
        } catch (IOException error) {
            if (onError != null) onError.accept(directory.toString(), error.getMessage());
            return List.of();
        }
        for (Path file : files) {
            String name = file.getFileName().toString();
            String id = "user:" + name.substring(0, name.length() - 5).toLowerCase(Locale.ROOT);
            try {
                String text = Files.readString(file, StandardCharsets.UTF_8);
                Rule parsed = parseRuleJson(id, text);
                byId.put(parsed.id(), parsed);
            } catch (IOException | IllegalArgumentException error) {
                if (onError != null) onError.accept(name, error.getMessage());
            }
        }
        return List.copyOf(byId.values());
    }

    @SuppressWarnings("unchecked")
    public static Rule parseRuleJson(String defaultId, String jsonText) {
        Object parsed = new MiniJsonParser(jsonText).parseValue();
        if (!(parsed instanceof Map<?, ?> rawObj)) {
            throw new IllegalArgumentException("Rule root must be a JSON object");
        }
        Map<String, Object> obj = (Map<String, Object>) rawObj;
        String id = obj.containsKey("id") ? requireString(obj.get("id"), "id") : defaultId;

        List<?> rawBlocks = requireList(obj.get("blocks"), "blocks");
        if (rawBlocks.isEmpty()) throw new IllegalArgumentException("blocks array cannot be empty");
        List<BlockMatcher> matchers = new ArrayList<>(rawBlocks.size());
        for (Object item : rawBlocks) {
            matchers.add(parseBlockMatcher(requireString(item, "blocks[]")));
        }

        Condition condition = obj.containsKey("when") ? parseCondition(obj.get("when")) : Condition.ALWAYS;

        List<LightEntry> lights = new ArrayList<>();
        if (obj.containsKey("light")) {
            lights.add(parseLightEntry(obj.get("light")));
        }
        if (obj.containsKey("lights")) {
            for (Object item : requireList(obj.get("lights"), "lights")) {
                lights.add(parseLightEntry(item));
            }
        }
        if (lights.isEmpty()) {
            throw new IllegalArgumentException("Rule must define 'light' or non-empty 'lights'");
        }
        return new Rule(id, List.copyOf(matchers), condition, List.copyOf(lights));
    }

    static BlockMatcher parseBlockMatcher(String raw) {
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) throw new IllegalArgumentException("Empty block matcher");
        int at = trimmed.lastIndexOf('@');
        if (at < 0) return new BlockMatcher(trimmed, -1, -1);
        String blockId = trimmed.substring(0, at).trim();
        String metaSpec = trimmed.substring(at + 1).trim();
        if (blockId.isEmpty() || metaSpec.isEmpty()) {
            throw new IllegalArgumentException("Malformed block@meta matcher: " + raw);
        }
        int dash = metaSpec.indexOf('-');
        if (dash < 0) {
            int m = Integer.parseInt(metaSpec);
            validateMeta(m);
            return new BlockMatcher(blockId, m, m);
        }
        int lo = Integer.parseInt(metaSpec.substring(0, dash).trim());
        int hi = Integer.parseInt(metaSpec.substring(dash + 1).trim());
        validateMeta(lo);
        validateMeta(hi);
        if (hi < lo) throw new IllegalArgumentException("Invalid metadata range: " + raw);
        return new BlockMatcher(blockId, lo, hi);
    }

    private static void validateMeta(int m) {
        if (m < 0 || m > 15) throw new IllegalArgumentException("Metadata out of range 0..15: " + m);
    }

    @SuppressWarnings("unchecked")
    private static Condition parseCondition(Object raw) {
        if (!(raw instanceof Map<?, ?> mapObj)) throw new IllegalArgumentException("'when' must be an object");
        Map<String, Object> map = (Map<String, Object>) mapObj;
        int[] metas = null;
        if (map.containsKey("meta")) {
            Object mv = map.get("meta");
            if (mv instanceof Number n) {
                int m = n.intValue();
                validateMeta(m);
                metas = new int[]{m};
            } else if (mv instanceof List<?> list) {
                metas = new int[list.size()];
                for (int i = 0; i < list.size(); i++) {
                    int m = requireNumber(list.get(i), "when.meta[]").intValue();
                    validateMeta(m);
                    metas[i] = m;
                }
            } else {
                throw new IllegalArgumentException("when.meta must be int or array");
            }
        }
        int mask = map.containsKey("metaMask") ? requireNumber(map.get("metaMask"), "when.metaMask").intValue() : -1;
        int val = map.containsKey("metaValue") ? requireNumber(map.get("metaValue"), "when.metaValue").intValue() : -1;
        Map<String, String> props = new LinkedHashMap<>();
        if (map.containsKey("properties")) {
            Object po = map.get("properties");
            if (!(po instanceof Map<?, ?> pm)) throw new IllegalArgumentException("when.properties must be an object");
            for (var e : pm.entrySet()) {
                props.put(e.getKey().toString(), Objects.toString(e.getValue()));
            }
        }
        return new Condition(metas, mask, val, Map.copyOf(props));
    }

    @SuppressWarnings("unchecked")
    private static LightEntry parseLightEntry(Object raw) {
        if (!(raw instanceof Map<?, ?> mapObj)) throw new IllegalArgumentException("Light spec must be an object");
        Map<String, Object> map = (Map<String, Object>) mapObj;
        String typeStr = map.containsKey("type") ? requireString(map.get("type"), "type").toLowerCase(Locale.ROOT) : "sphere";
        Shape shape = switch (typeStr) {
            case "sphere" -> Shape.SPHERE;
            case "cylinder" -> Shape.CYLINDER;
            case "rect" -> Shape.RECT;
            case "disk" -> Shape.DISK;
            default -> throw new IllegalArgumentException("Unknown light shape: " + typeStr);
        };
        PositionSpec pos = map.containsKey("position") ? parsePosition(map.get("position")) : PositionSpec.CENTROID;
        boolean hasColor = map.containsKey("color");
        float cr = 1f, cg = 1f, cb = 1f;
        if (hasColor) {
            float[] c = parseFloat3(map.get("color"), "color");
            if (c[0] < 0f || c[1] < 0f || c[2] < 0f) throw new IllegalArgumentException("color channels must be >= 0");
            cr = c[0]; cg = c[1]; cb = c[2];
        }
        boolean hasIntensity = map.containsKey("intensity");
        float intensity = hasIntensity ? requirePositiveFloat(map.get("intensity"), "intensity") : 0f;
        float volScale = map.containsKey("volumetricRadianceScale")
                ? Math.max(0f, requireFloat(map.get("volumetricRadianceScale"), "volumetricRadianceScale"))
                : DEFAULT_VOLUMETRIC_SCALE;
        float radius = map.containsKey("radius") ? requirePositiveFloat(map.get("radius"), "radius") : DEFAULT_RADIUS;
        VecSpec axis = map.containsKey("axis") ? parseVecSpec(map.get("axis"), "axis") : VecSpec.literal(0f, 1f, 0f);
        float axisLength = map.containsKey("axisLength") ? requirePositiveFloat(map.get("axisLength"), "axisLength") : 1.0f;
        VecSpec xAxis = map.containsKey("xAxis") ? parseVecSpec(map.get("xAxis"), "xAxis") : VecSpec.literal(1f, 0f, 0f);
        VecSpec yAxis = map.containsKey("yAxis") ? parseVecSpec(map.get("yAxis"), "yAxis") : VecSpec.literal(0f, 1f, 0f);
        float xSize = shape == Shape.DISK
                ? (map.containsKey("xRadius") ? requirePositiveFloat(map.get("xRadius"), "xRadius") : 0.5f)
                : (map.containsKey("xSize") ? requirePositiveFloat(map.get("xSize"), "xSize") : 1.0f);
        float ySize = shape == Shape.DISK
                ? (map.containsKey("yRadius") ? requirePositiveFloat(map.get("yRadius"), "yRadius") : 0.5f)
                : (map.containsKey("ySize") ? requirePositiveFloat(map.get("ySize"), "ySize") : 1.0f);
        VecSpec direction = map.containsKey("direction")
                ? parseVecSpec(map.get("direction"), "direction") : VecSpec.literal(0f, 0f, -1f);
        ShapingSpec shaping = map.containsKey("shaping") ? parseShaping(map.get("shaping")) : null;
        String category = map.containsKey("category")
                ? requireString(map.get("category"), "category").toLowerCase(Locale.ROOT) : "generic";
        return new LightEntry(shape, pos, hasColor, cr, cg, cb, hasIntensity, intensity, volScale,
                radius, axis, axisLength, xAxis, xSize, yAxis, ySize, direction, shaping, category);
    }

    @SuppressWarnings("unchecked")
    private static PositionSpec parsePosition(Object raw) {
        if (!(raw instanceof Map<?, ?> mapObj)) throw new IllegalArgumentException("position must be an object");
        Map<String, Object> map = (Map<String, Object>) mapObj;
        String type = map.containsKey("type") ? requireString(map.get("type"), "position.type").toLowerCase(Locale.ROOT) : "offset";
        return switch (type) {
            case "centroid" -> PositionSpec.CENTROID;
            case "offset" -> new PositionSpec(PositionType.OFFSET,
                    requireFloat(map.get("x"), "position.x"),
                    requireFloat(map.get("y"), "position.y"),
                    requireFloat(map.get("z"), "position.z"), 1.0f);
            case "facing_offset" -> {
                float[] base = parseFloat3(map.get("base"), "position.base");
                float scale = map.containsKey("scale") ? requireFloat(map.get("scale"), "position.scale") : 1.0f;
                yield new PositionSpec(PositionType.FACING_OFFSET, base[0], base[1], base[2], scale);
            }
            default -> throw new IllegalArgumentException("Unknown position.type: " + type);
        };
    }

    @SuppressWarnings("unchecked")
    private static ShapingSpec parseShaping(Object raw) {
        if (!(raw instanceof Map<?, ?> mapObj)) throw new IllegalArgumentException("shaping must be an object");
        Map<String, Object> map = (Map<String, Object>) mapObj;
        VecSpec dir = map.containsKey("direction")
                ? parseVecSpec(map.get("direction"), "shaping.direction") : VecSpec.literal(0f, -1f, 0f);
        float angle = map.containsKey("coneAngleDegrees")
                ? requireFloat(map.get("coneAngleDegrees"), "shaping.coneAngleDegrees") : 90.0f;
        float softness = map.containsKey("coneSoftness")
                ? requireFloat(map.get("coneSoftness"), "shaping.coneSoftness") : 0.25f;
        float focus = map.containsKey("focusExponent")
                ? requireFloat(map.get("focusExponent"), "shaping.focusExponent") : 1.0f;
        return new ShapingSpec(dir, angle, softness, focus);
    }

    private static VecSpec parseVecSpec(Object raw, String field) {
        if (raw instanceof String s) {
            return switch (s.toLowerCase(Locale.ROOT)) {
                case "facing" -> new VecSpec(VectorRef.FACING, 0f, 0f, 0f);
                case "facing_opposite" -> new VecSpec(VectorRef.FACING_OPPOSITE, 0f, 0f, 0f);
                case "facing_axis" -> new VecSpec(VectorRef.FACING_AXIS, 0f, 0f, 0f);
                default -> throw new IllegalArgumentException("Unknown vector reference for " + field + ": " + s);
            };
        }
        float[] v = parseFloat3(raw, field);
        return VecSpec.literal(v[0], v[1], v[2]);
    }

    private static float[] parseFloat3(Object raw, String field) {
        List<?> list = requireList(raw, field);
        if (list.size() != 3) throw new IllegalArgumentException(field + " must have 3 elements");
        return new float[]{
                requireFloat(list.get(0), field + "[0]"),
                requireFloat(list.get(1), field + "[1]"),
                requireFloat(list.get(2), field + "[2]")
        };
    }

    private static String requireString(Object raw, String field) {
        if (!(raw instanceof String s)) throw new IllegalArgumentException(field + " must be a string");
        return s;
    }

    private static List<?> requireList(Object raw, String field) {
        if (!(raw instanceof List<?> list)) throw new IllegalArgumentException(field + " must be an array");
        return list;
    }

    private static Number requireNumber(Object raw, String field) {
        if (!(raw instanceof Number n)) throw new IllegalArgumentException(field + " must be a number");
        return n;
    }

    private static float requireFloat(Object raw, String field) {
        float v = requireNumber(raw, field).floatValue();
        if (!Float.isFinite(v)) throw new IllegalArgumentException(field + " must be finite");
        return v;
    }

    private static float requirePositiveFloat(Object raw, String field) {
        float v = requireFloat(raw, field);
        if (v <= 0f) throw new IllegalArgumentException(field + " must be > 0");
        return v;
    }

    /** Parses a single RFC-8259 JSON value (tolerating // line comments) with no external dependencies. */
    public static Object parseJsonValue(String json) {
        var parser = new MiniJsonParser(json);
        Object val = parser.parseValue();
        parser.expectEnd();
        return val;
    }

    /** Minimal RFC-8259 JSON parser (also tolerates // line comments in user config files). */
    static final class MiniJsonParser {
        private final String s;
        private int pos;

        MiniJsonParser(String s) {
            this.s = Objects.requireNonNull(s, "json");
        }

        Object parseValue() {
            skipWs();
            Object v = readValue();
            skipWs();
            if (pos != s.length()) throw new IllegalArgumentException("Trailing JSON content at offset " + pos);
            return v;
        }

        private Object readValue() {
            skipWs();
            if (pos >= s.length()) throw new IllegalArgumentException("Unexpected end of JSON");
            char c = s.charAt(pos);
            return switch (c) {
                case '{' -> readObject();
                case '[' -> readArray();
                case '"' -> readString();
                case 't' -> { expect("true"); yield Boolean.TRUE; }
                case 'f' -> { expect("false"); yield Boolean.FALSE; }
                case 'n' -> { expect("null"); yield null; }
                default -> readNumber();
            };
        }

        private Map<String, Object> readObject() {
            pos++; // '{'
            skipWs();
            var map = new LinkedHashMap<String, Object>();
            if (pos < s.length() && s.charAt(pos) == '}') { pos++; return map; }
            while (true) {
                skipWs();
                if (pos >= s.length() || s.charAt(pos) != '"') {
                    throw new IllegalArgumentException("Expected object key at " + pos);
                }
                String key = readString();
                skipWs();
                if (pos >= s.length() || s.charAt(pos) != ':') {
                    throw new IllegalArgumentException("Expected ':' at " + pos);
                }
                pos++;
                map.put(key, readValue());
                skipWs();
                if (pos >= s.length()) throw new IllegalArgumentException("Unterminated object");
                char sep = s.charAt(pos++);
                if (sep == '}') return map;
                if (sep != ',') throw new IllegalArgumentException("Expected ',' or '}' at " + (pos - 1));
            }
        }

        private List<Object> readArray() {
            pos++; // '['
            skipWs();
            var list = new ArrayList<Object>();
            if (pos < s.length() && s.charAt(pos) == ']') { pos++; return list; }
            while (true) {
                list.add(readValue());
                skipWs();
                if (pos >= s.length()) throw new IllegalArgumentException("Unterminated array");
                char sep = s.charAt(pos++);
                if (sep == ']') return list;
                if (sep != ',') throw new IllegalArgumentException("Expected ',' or ']' at " + (pos - 1));
            }
        }

        private String readString() {
            pos++; // '"'
            var sb = new StringBuilder();
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    if (pos >= s.length()) throw new IllegalArgumentException("Unterminated escape");
                    char esc = s.charAt(pos++);
                    switch (esc) {
                        case '"', '\\', '/' -> sb.append(esc);
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            if (pos + 4 > s.length()) throw new IllegalArgumentException("Bad unicode escape");
                            sb.append((char) Integer.parseInt(s.substring(pos, pos + 4), 16));
                            pos += 4;
                        }
                        default -> throw new IllegalArgumentException("Invalid escape \\" + esc);
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("Unterminated string");
        }

        private Number readNumber() {
            int start = pos;
            if (s.charAt(pos) == '-') pos++;
            while (pos < s.length() && Character.isDigit(s.charAt(pos))) pos++;
            boolean isFloat = false;
            if (pos < s.length() && s.charAt(pos) == '.') {
                isFloat = true;
                pos++;
                while (pos < s.length() && Character.isDigit(s.charAt(pos))) pos++;
            }
            if (pos < s.length() && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                isFloat = true;
                pos++;
                if (pos < s.length() && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) pos++;
                while (pos < s.length() && Character.isDigit(s.charAt(pos))) pos++;
            }
            String token = s.substring(start, pos);
            if (token.isEmpty() || "-".equals(token)) {
                throw new IllegalArgumentException("Invalid JSON number at " + start);
            }
            return isFloat ? Double.parseDouble(token) : Long.parseLong(token);
        }

        private void expect(String literal) {
            if (!s.startsWith(literal, pos)) {
                throw new IllegalArgumentException("Expected " + literal + " at " + pos);
            }
            pos += literal.length();
        }

        void expectEnd() {
            skipWs();
            if (pos != s.length()) {
                throw new IllegalArgumentException("Unexpected trailing JSON content at " + pos);
            }
        }

        private void skipWs() {
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                    pos++;
                } else if (c == '/' && pos + 1 < s.length() && s.charAt(pos + 1) == '/') {
                    pos += 2;
                    while (pos < s.length() && s.charAt(pos) != '\n') pos++;
                } else {
                    break;
                }
            }
        }
    }
}
