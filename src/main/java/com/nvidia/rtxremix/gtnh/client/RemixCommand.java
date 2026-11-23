package com.nvidia.rtxremix.gtnh.client;

import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommandSender;
import net.minecraft.util.ChatComponentText;

import java.util.List;

final class RemixCommand extends CommandBase {
    private static final String[] PRESETS = {"ultra", "high", "medium", "low"};
    @Override
    public String getCommandName() { return "rtxremix"; }

    @Override
    public String getCommandUsage(ICommandSender sender) {
        return "/rtxremix <on|off|status|settings|preset ultra|high|medium|low>";
    }

    @Override
    public int getRequiredPermissionLevel() { return 0; }

    @Override
    public void processCommand(ICommandSender sender, String[] arguments) {
        if (arguments.length == 1 && arguments[0].equals("settings")) {
            RemixClient.requestGraphicsMenu();
            return;
        }
        String message = arguments.length == 1 ? switch (arguments[0]) {
            case "on" -> RemixClient.enable();
            case "off" -> RemixClient.disable();
            case "status" -> RemixClient.status() + RemixClient.graphicsStatus();
            default -> getCommandUsage(sender);
        } : arguments.length == 2 && arguments[0].equals("preset")
                ? setPreset(arguments[1], sender) : getCommandUsage(sender);
        sender.addChatMessage(new ChatComponentText(message));
    }

    private String setPreset(String name, ICommandSender sender) {
        for (int i = 0; i < PRESETS.length; i++) {
            if (name.equals(PRESETS[i])) return RemixClient.preset(name, i);
        }
        return getCommandUsage(sender);
    }

    @Override
    public List<String> addTabCompletionOptions(ICommandSender sender, String[] arguments) {
        if (arguments.length == 1) return getListOfStringsMatchingLastWord(arguments, "on", "off", "status", "settings", "preset");
        if (arguments.length == 2 && arguments[0].equals("preset")) {
            return getListOfStringsMatchingLastWord(arguments, PRESETS);
        }
        return List.of();
    }
}
