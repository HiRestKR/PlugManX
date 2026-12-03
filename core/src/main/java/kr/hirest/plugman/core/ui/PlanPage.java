package kr.hirest.plugman.core.ui;

import kr.hirest.plugman.core.command.CommandEnv;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.plan.JarFileInfo;
import kr.hirest.plugman.core.plan.PlanText;
import kr.hirest.plugman.core.platform.JarDescriptor;
import net.kyori.adventure.text.Component;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

/**
 * What comes before an operation: planning, the plan to confirm, a refusal. Main thread unless said otherwise.
 */
final class PlanPage {
    private final CommandEnv env;
    private final UiDesk desk;

    PlanPage(CommandEnv env, UiDesk desk) {
        this.env = env;
        this.desk = desk;
    }

    /**
     * @param versions what the files of the plan hold
     */
    record Draft(Plan plan, Map<Path, String> versions) {
    }

    /**
     * A plan with the dependents mode of now; it takes no place in the line.
     */
    CompletableFuture<Plan> plan(Op op, PluginId target, boolean data, boolean force) {
        return env.launcher().plan(op, List.of(target), false, new OpOptions(data, force, env.config().values().dependentsMode()));
    }

    /**
     * Reads the folders again, off the main thread; unchanged files come from the cache. Any thread.
     */
    CompletableFuture<Draft> draft(Plan plan) {
        if (plan.jars().isEmpty()) return CompletableFuture.completedFuture(new Draft(plan, Map.of()));
        var out = new CompletableFuture<Draft>();
        try {
            env.platform().tasks().async(() -> {
                try {
                    out.complete(new Draft(plan, env.files().scan().stream().filter(file -> file.descriptor().isPresent())
                        .collect(Collectors.toMap(JarFileInfo::path, file -> file.descriptor().map(JarDescriptor::version).orElseThrow(), (a, b) -> a))));
                } catch (Throwable t) {
                    out.completeExceptionally(t);
                }
            });
        } catch (Throwable t) {
            out.completeExceptionally(t);
        }
        return out;
    }

    /**
     * @return its serial
     */
    long planning(UUID player, String name) {
        return notice(player, MessageKey.GUI_PLANNING_TITLE, List.of(env.messages().get(MessageKey.GUI_PLANNING_TEXT)), MessageKey.GUI_CANCEL, name);
    }

    void refused(UUID player, Component text, String name) {
        notice(player, MessageKey.GUI_REFUSED_TITLE, List.of(text), MessageKey.GUI_BACK, name);
    }

    void nothing(UUID player, Plan plan, String name) {
        var lines = new ArrayList<Component>();
        lines.add(env.messages().get(MessageKey.DRYRUN_NOTHING));
        skips(plan, lines);
        notice(player, MessageKey.GUI_REFUSED_TITLE, lines, MessageKey.GUI_BACK, name);
    }

    private long notice(UUID player, MessageKey title, List<Component> body, MessageKey button, String back) {
        return desk.show(player, serial -> new NoticeScreen(serial, env.messages().get(title), body,
            UiButton.of(env.messages().get(button), new UiAction.Detail(back))));
    }

    /**
     * The plan to confirm, or why there is none.
     */
    void show(UUID player, Draft draft, String name, Optional<MessageKey> notice) {
        var messages = env.messages();
        var plan = draft.plan();
        if (plan.refusal().isPresent()) {
            refused(player, messages.get(UiText.cut(plan.refusal().get())), name);
        } else if (PlanText.members(plan).isEmpty()) {
            nothing(player, plan, name);
        } else {
            var body = new ArrayList<Component>();
            notice.ifPresent(key -> body.add(messages.get(key)));
            body.addAll(lines(draft));
            desk.show(player, serial -> new ConfirmScreen(serial, messages.get(MessageKey.GUI_CONFIRM_TITLE, messages.name(plan.op())), body,
                UiButton.of(messages.get(MessageKey.GUI_RUN), new UiAction.Execute(plan)),
                UiButton.of(messages.get(MessageKey.GUI_CANCEL), new UiAction.Detail(name))));
        }
    }

    private List<Component> lines(Draft draft) {
        var messages = env.messages();
        var plan = draft.plan();
        var running = env.platform().plugins().stream().collect(Collectors.toMap(PluginInfo::id, PluginInfo::version, (a, b) -> a));
        var lines = new ArrayList<Component>();
        if (env.launcher().needsConfirm(plan)) lines.add(messages.get(MessageKey.GUI_CONFIRM_MANY, PlanText.members(plan).size()));
        if (!plan.unloadOrder().isEmpty()) lines.add(messages.get(MessageKey.DRYRUN_DOWN, UiText.names(plan.unloadOrder())));
        if (!plan.loadOrder().isEmpty()) lines.add(messages.get(MessageKey.DRYRUN_UP, UiText.names(plan.loadOrder())));
        UiText.capped(messages, lines, plan.jars().entrySet(), entry -> messages.get(MessageKey.DRYRUN_JAR, UiText.cut(entry.getKey().name()),
            UiText.cut(running.getOrDefault(entry.getKey(), "-")), UiText.cut(draft.versions().getOrDefault(entry.getValue(), "-"))));
        UiText.capped(messages, lines, plan.findings(), found -> messages.get(MessageKey.DRYRUN_FINDING, UiText.cut(found.plugin().name()),
            messages.name(found.feature()), messages.name(found.support()), UiText.cut(found.evidence())));
        UiText.capped(messages, lines, plan.risks(), risk -> messages.get(MessageKey.DRYRUN_RISK, UiText.cut(risk)));
        skips(plan, lines);
        return lines;
    }

    private void skips(Plan plan, List<Component> lines) {
        UiText.capped(env.messages(), lines, plan.skipped(), skip ->
            env.messages().get(MessageKey.DRYRUN_SKIP, UiText.cut(skip.id().name()), UiText.cut(skip.reason())));
    }
}
