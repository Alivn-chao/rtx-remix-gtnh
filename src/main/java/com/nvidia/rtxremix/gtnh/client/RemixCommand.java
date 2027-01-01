package com.nvidia.rtxremix.gtnh.client;

import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommandSender;
import net.minecraft.util.ChatComponentText;

import java.util.List;

final class RemixCommand extends CommandBase {
    private static final String[] PRESETS = {"ultra", "high", "medium", "low"};
    private static final String[] LIGHTS_ACTIONS = {"reload", "status"};
    private static final String[] ZONE_ACTIONS = {"define", "quick", "remove", "list"};
    private static final String[] ZONE_PRESETS = {"reactor", "warm_hall", "cave"};
    private static final String[] CONF_ACTIONS = {"reload", "status"};
    private static final String[] BENCH_ACTIONS = {"start", "stop", "status", "path"};
    private static final String[] CAM_ACTIONS = {"record", "add", "save", "play", "pause", "resume", "seek", "stop", "list", "delete", "status"};
    private static final String[] SHOT_ACTIONS = {"mark", "goto", "snap", "list", "remove"};

    @Override
    public String getCommandName() { return "rtxremix"; }

    @Override
    public String getCommandUsage(ICommandSender sender) {
        return "/rtxremix <on|off|status|settings|lights [reload|status]|heldlights|preset <...>|zone <...>|conf <...>|bench <...>|cam <...>|shot <...>>";
    }

    @Override
    public int getRequiredPermissionLevel() { return 0; }

    @Override
    public void processCommand(ICommandSender sender, String[] arguments) {
        if (arguments.length == 1 && arguments[0].equals("settings")) {
            RemixClient.requestGraphicsMenu();
            return;
        }
        if (arguments.length == 1 && arguments[0].equals("lights")) {
            RemixClient.requestBlockLightsMenu();
            return;
        }
        String message;
        if (arguments.length == 1) {
            message = switch (arguments[0]) {
                case "on" -> RemixClient.enable();
                case "off" -> RemixClient.disable();
                case "status" -> RemixClient.status() + RemixClient.graphicsStatus();
                case "heldlights" -> RemixClient.toggleHeldLights();
                default -> getCommandUsage(sender);
            };
        } else if (arguments.length == 2 && arguments[0].equals("lights")) {
            message = switch (arguments[1]) {
                case "reload" -> RemixClient.reloadBlockLightRules();
                case "status" -> RemixClient.blockLightRulesStatus();
                default -> getCommandUsage(sender);
            };
        } else if (arguments.length == 2 && arguments[0].equals("preset")) {
            message = setPreset(arguments[1], sender);
        } else if (arguments.length >= 2 && arguments[0].equals("zone")) {
            message = handleZone(arguments);
        } else if (arguments.length >= 2 && arguments[0].equals("bench")) {
            message = RemixClient.handleBenchCommand(arguments);
        } else if (arguments.length >= 2 && arguments[0].equals("cam")) {
            message = RemixClient.handleCamCommand(arguments);
        } else if (arguments.length >= 2 && arguments[0].equals("shot")) {
            message = RemixClient.handleShotCommand(arguments);
        } else if (arguments.length == 2 && arguments[0].equals("conf")) {
            message = switch (arguments[1]) {
                case "reload" -> RemixClient.reloadConfigLayers();
                case "status" -> RemixClient.configLayerStatus();
                default -> getCommandUsage(sender);
            };
        } else {
            message = getCommandUsage(sender);
        }
        sender.addChatMessage(new ChatComponentText(message));
    }

    private String handleZone(String[] arguments) {
        return switch (arguments[1]) {
            case "define" -> arguments.length >= 3
                    ? RemixClient.defineZone(arguments, 2)
                    : "Usage: /rtxremix zone define <name> [--inner r] [--outer r] [--center x y z] | [--box x1 y1 z1 x2 y2 z2 --fade d] [--dim <id|any>] [--channel <stem>]";
            case "quick" -> handleQuickZone(arguments);
            case "remove" -> arguments.length == 3
                    ? RemixClient.removeZone(arguments[2])
                    : "Usage: /rtxremix zone remove <name>";
            case "list" -> RemixClient.listZones();
            default -> "Usage: /rtxremix zone <define|quick|remove|list>";
        };
    }

    private String handleQuickZone(String[] arguments) {
        if (arguments.length < 4 || arguments.length > 5) {
            return "Usage: /rtxremix zone quick <name> <reactor|warm_hall|cave|stem> [radius]";
        }
        double radius = 16.0;
        if (arguments.length == 5) {
            try {
                radius = Double.parseDouble(arguments[4]);
            } catch (NumberFormatException ignored) {
                return "RTX Remix zone error: invalid radius '" + arguments[4] + "'.";
            }
        }
        return RemixClient.defineQuickZone(arguments[2], arguments[3], radius);
    }

    private String setPreset(String name, ICommandSender sender) {
        for (int i = 0; i < PRESETS.length; i++) {
            if (name.equals(PRESETS[i])) return RemixClient.preset(name, i);
        }
        return getCommandUsage(sender);
    }

    @Override
    public List<String> addTabCompletionOptions(ICommandSender sender, String[] arguments) {
        if (arguments.length == 1) {
            return getListOfStringsMatchingLastWord(arguments,
                    "on", "off", "status", "settings", "lights", "heldlights", "preset", "zone", "conf", "bench", "cam", "shot");
        }
        if (arguments.length == 2) {
            return switch (arguments[0]) {
                case "lights" -> getListOfStringsMatchingLastWord(arguments, LIGHTS_ACTIONS);
                case "preset" -> getListOfStringsMatchingLastWord(arguments, PRESETS);
                case "zone" -> getListOfStringsMatchingLastWord(arguments, ZONE_ACTIONS);
                case "conf" -> getListOfStringsMatchingLastWord(arguments, CONF_ACTIONS);
                case "bench" -> getListOfStringsMatchingLastWord(arguments, BENCH_ACTIONS);
                case "cam" -> getListOfStringsMatchingLastWord(arguments, CAM_ACTIONS);
                case "shot" -> getListOfStringsMatchingLastWord(arguments, SHOT_ACTIONS);
                default -> List.of();
            };
        }
        if (arguments.length == 4 && arguments[0].equals("zone") && arguments[1].equals("quick")) {
            return getListOfStringsMatchingLastWord(arguments, ZONE_PRESETS);
        }
        if (arguments.length >= 4 && arguments[0].equals("zone") && arguments[1].equals("define")) {
            return getListOfStringsMatchingLastWord(arguments,
                    "--inner", "--outer", "--center", "--box", "--fade", "--dim", "--channel");
        }
        return List.of();
    }
}
