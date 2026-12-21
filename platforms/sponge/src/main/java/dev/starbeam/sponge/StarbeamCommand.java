package dev.starbeam.sponge;

import dev.starbeam.platform.PlatformService;
import dev.starbeam.platform.command.PlatformCommandService;
import dev.starbeam.platform.command.PlatformCommandSource;
import net.kyori.adventure.text.Component;
import org.spongepowered.api.command.Command;
import org.spongepowered.api.command.CommandCause;
import org.spongepowered.api.command.CommandCompletion;
import org.spongepowered.api.command.CommandResult;
import org.spongepowered.api.command.exception.CommandException;
import org.spongepowered.api.command.parameter.ArgumentReader;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Thin Sponge {@code /starbeam} adapter over platform-core's loader-neutral
 * {@link PlatformCommandService}. All parsing, localization, region routing and side effects live
 * in the shared runtime; this class only:
 *
 * <ul>
 *   <li>wraps the {@link CommandCause} in a {@link SpongeCommandSource} (name, permission,
 *       world/block position for player-relative commands, Adventure message sink),</li>
 *   <li>splits the raw argument string and forwards {@code execute(source, args)} / {@code
 *       complete(args)},</li>
 *   <li>maps the shared boolean result to a Sponge {@link CommandResult}.</li>
 * </ul>
 *
 * <p>Supports the complete shared command surface: {@code status, groups, at, set, break, build
 * (room5|room9|two|s1|clear), selftest, audit, auditdeep, save, archivecheck, archiveload,
 * sbm-save, sbm-verify, sbm-load, sbm-info, regions, region (list|info|load|unload|reload|loadall|
 * unloadall|create|remove), oracle (status|stats|demo on|demo off|clear|off), notify, perf
 * (status|report|csv|reset|on|off|track), glass, viz [stop|[radius] [seconds] [ghost]], api,
 * runtime (pause|resume), bench, reload, help}. Coordinates are world coordinates.</p>
 */
final class StarbeamCommand implements Command.Raw {
    static final String PERMISSION = PlatformCommandSource.PERMISSION; // starbeam.admin

    private final StarbeamSpongePlugin plugin;

    StarbeamCommand(StarbeamSpongePlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public CommandResult process(CommandCause cause, ArgumentReader.Mutable arguments) throws CommandException {
        PlatformService service = plugin.service();
        SpongeCommandSource source = new SpongeCommandSource(cause);
        if (service == null) {
            String msg = plugin.config() == null
                    ? "Starbeam is not initialized yet (the server start event has not run or startup failed); see the server log."
                    : "Starbeam failed to start; see the server log: " + plugin.lastFailure();
            source.sendMessage("[Starbeam] " + msg);
            return CommandResult.error(Component.text(msg));
        }
        String raw = arguments.remaining();
        String[] args = split(raw);
        try {
            boolean ok = service.commands().execute(source, args);
            return ok ? CommandResult.success() : CommandResult.error(Component.text("Starbeam command failed"));
        } catch (Throwable t) {
            plugin.log().warn("Starbeam command '{}' failed: {}", raw, t.toString());
            source.sendMessage("[Starbeam] command failed: " + t);
            return CommandResult.error(Component.text("Starbeam command failed: " + t.getMessage()));
        }
    }

    @Override
    public List<CommandCompletion> complete(CommandCause cause, ArgumentReader.Mutable arguments) {
        PlatformService service = plugin.service();
        if (service == null) {
            return List.of();
        }
        try {
            String[] args = splitForCompletion(arguments.remaining());
            List<String> candidates = service.commands().complete(args);
            List<CommandCompletion> out = new ArrayList<>(candidates.size());
            for (String c : candidates) {
                if (c != null && !c.isEmpty()) {
                    out.add(CommandCompletion.of(c));
                }
            }
            return out;
        } catch (Throwable t) {
            return List.of();
        }
    }

    @Override
    public boolean canExecute(CommandCause cause) {
        return cause.hasPermission(PERMISSION);
    }

    @Override
    public Optional<Component> shortDescription(CommandCause cause) {
        return Optional.of(Component.text("Starbeam airtightness engine commands (multi-region, archives, audits)"));
    }

    @Override
    public Optional<Component> extendedDescription(CommandCause cause) {
        return Optional.of(Component.text("Full Starbeam 1.1 control surface: status/groups/at, world edits "
                + "(set/break/build/selftest), audits/glass/viz, group archive + .sbm save/verify/load, region "
                + "management, takeover oracles, performance tracking, runtime pause/resume and benchmarks."));
    }

    @Override
    public Component usage(CommandCause cause) {
        return Component.text("/starbeam <status|groups|at|set|break|build|selftest|audit|auditdeep|save|archivecheck|"
                + "archiveload|sbm-save|sbm-verify|sbm-load|sbm-info|regions|region|oracle|notify|perf|glass|viz|api|"
                + "runtime|bench|reload|help> ...");
    }

    /** Splits a raw argument string the same way the shared command service expects. */
    static String[] split(String raw) {
        if (raw == null) {
            return new String[0];
        }
        String t = raw.trim();
        return t.isEmpty() ? new String[0] : t.split("\\s+");
    }

    /**
     * Completion-aware split: preserves a trailing empty argument when the raw input ends in
     * whitespace (e.g. {@code "groups "} -> {@code ["groups", ""]}), so the shared completer knows
     * which argument position is being completed.
     */
    static String[] splitForCompletion(String raw) {
        if (raw == null || raw.isEmpty()) {
            return new String[0];
        }
        boolean trailingSpace = Character.isWhitespace(raw.charAt(raw.length() - 1));
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return new String[0];
        }
        String[] parts = trimmed.split("\\s+");
        if (trailingSpace) {
            String[] ext = new String[parts.length + 1];
            System.arraycopy(parts, 0, ext, 0, parts.length);
            ext[parts.length] = "";
            return ext;
        }
        return parts;
    }
}
