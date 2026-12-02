package com.neonei.exporter.command;

import com.neonei.exporter.job.ExportJob;
import com.neonei.exporter.job.ExportJobManager;
import com.neonei.exporter.job.ExportMode;
import net.minecraft.command.CommandBase;
import net.minecraft.command.CommandException;
import net.minecraft.command.ICommandSender;
import net.minecraft.command.WrongUsageException;
import net.minecraft.util.ChatComponentText;

import java.util.Collections;
import java.util.List;

public final class NeoNeiCommand extends CommandBase {
    private final ExportJobManager jobs;

    public NeoNeiCommand(ExportJobManager jobs) {
        this.jobs = jobs;
    }

    @Override
    public String getCommandName() {
        return "neonei";
    }

    @Override
    public String getCommandUsage(ICommandSender sender) {
        return "/neonei <status|export <data|icons|locale|all>|cancel>";
    }

    @Override
    public int getRequiredPermissionLevel() {
        return 0;
    }

    @Override
    public void processCommand(ICommandSender sender, String[] args) {
        if (args.length == 1 && "status".equals(args[0])) {
            ExportJob job = jobs.job(null);
            String summary = job == null ? "No export jobs yet" : job.mode().jsonName() + " " + job.state() +
                    " (" + job.stage() + ": " + job.completed() + "/" + job.total() + ")";
            say(sender, summary + (jobs.hasRunner() ? "" : " — no collector registered"));
        } else if (args.length == 1 && "cancel".equals(args[0])) {
            ExportJob job = jobs.cancel();
            say(sender, job == null ? "No active export to cancel" : "Cancellation requested for " + job.id());
        } else if (args.length == 2 && "export".equals(args[0])) {
            try {
                ExportJob job = jobs.start(ExportMode.parse(args[1]), Collections.emptyList());
                say(sender, "Started " + job.mode().jsonName() + " export " + job.id() +
                        (jobs.hasRunner() ? "" : " (no collector registered)"));
            } catch (IllegalArgumentException | ExportJobManager.BusyException failure) {
                throw new CommandException(failure.getMessage());
            }
        } else {
            throw new WrongUsageException(getCommandUsage(sender));
        }
    }

    @Override
    public List<String> addTabCompletionOptions(ICommandSender sender, String[] args) {
        if (args.length == 1) return getListOfStringsMatchingLastWord(args, "status", "export", "cancel");
        if (args.length == 2 && "export".equals(args[0])) {
            return getListOfStringsMatchingLastWord(args, "data", "icons", "locale", "all");
        }
        return Collections.emptyList();
    }

    private static void say(ICommandSender sender, String text) {
        sender.addChatMessage(new ChatComponentText("[NeoNEI] " + text));
    }
}
