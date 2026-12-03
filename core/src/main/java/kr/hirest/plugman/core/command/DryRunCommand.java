package kr.hirest.plugman.core.command;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.plan.JarFileInfo;
import kr.hirest.plugman.core.plan.PlanText;
import kr.hirest.plugman.core.platform.JarDescriptor;
import net.kyori.adventure.text.Component;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * dryrun: shows the plan an operation would run, and changes nothing. The operation is the first word when another word
 * follows, else reload.
 */
final class DryRunCommand {
    private final CommandEnv env;
    private final Planning planning;

    DryRunCommand(CommandEnv env, Planning planning) {
        this.env = env;
        this.planning = planning;
    }

    void register(Map<Sub, Consumer<Call>> handlers) {
        handlers.put(Sub.DRYRUN, this::dryrun);
    }

    private void dryrun(Call call) {
        var words = call.args().words();
        var given = words.size() > 1 ? Sub.of(words.getFirst()).filter(sub -> sub.op().isPresent()) : Optional.<Sub>empty();
        var sub = given.orElse(Sub.RELOAD);
        var op = sub.op().orElseThrow();
        var rest = given.isPresent() ? words.subList(1, words.size()) : words;
        var unknown = call.args().flags().stream().filter(flag -> !sub.flags().contains(flag)).sorted().findFirst();
        if (unknown.isPresent()) {
            call.reply().line(MessageKey.ERROR_UNKNOWN_FLAG, unknown.get());
            call.reply().line(env.usage(sub));
            return;
        }
        env.then(call.reply(), planning.draft(op, call.args(), rest, sub.allPermission().isPresent()), draft -> {
            if (draft.rejected()) Planning.answer(call.reply(), draft);
            else env.async(call.reply(), () -> call.reply().body(lines(op, rest, draft.plan(), draft.versions())));
        });
    }

    private List<Component> lines(Op op, List<String> words, Plan plan, Map<PluginId, String> running) {
        var messages = env.messages();
        var lines = new ArrayList<Component>();
        var subject = plan.all() ? "all" : plan.targets().isEmpty() ? String.join(" ", words) : Names.join(plan.targets());
        lines.add(messages.get(MessageKey.DRYRUN_HEADER, messages.name(op), subject));
        if (!plan.unloadOrder().isEmpty()) lines.add(messages.get(MessageKey.DRYRUN_DOWN, Names.join(plan.unloadOrder())));
        if (!plan.loadOrder().isEmpty()) lines.add(messages.get(MessageKey.DRYRUN_UP, Names.join(plan.loadOrder())));
        var found = plan.jars().isEmpty() ? Map.<Path, String>of() : jarVersions();
        plan.jars().forEach((id, jar) -> lines.add(messages.get(MessageKey.DRYRUN_JAR, id.name(),
            running.getOrDefault(id, "-"), found.getOrDefault(jar, "-"))));
        for (var finding : plan.findings())
            lines.add(messages.get(MessageKey.DRYRUN_FINDING, finding.plugin().name(), messages.name(finding.feature()),
                messages.name(finding.support()), finding.evidence()));
        plan.risks().forEach(risk -> lines.add(messages.get(MessageKey.DRYRUN_RISK, risk)));
        plan.skipped().forEach(skip -> lines.add(messages.get(MessageKey.DRYRUN_SKIP, skip.id().name(), skip.reason())));
        var members = PlanText.members(plan).size();
        if (plan.refusal().isPresent()) {
            lines.add(messages.get(MessageKey.DRYRUN_REFUSED, plan.refusal().get()));
        } else if (members == 0) {
            lines.add(messages.get(MessageKey.DRYRUN_NOTHING));
        } else {
            if (env.launcher().needsConfirm(plan)) lines.add(messages.get(MessageKey.DRYRUN_CONFIRM, members));
            lines.add(messages.get(MessageKey.DRYRUN_OK));
        }
        return lines;
    }

    /**
     * Reads the folders again; unchanged files come from the cache of the scan that made the plan.
     */
    private Map<Path, String> jarVersions() {
        return env.files().scan().stream().filter(file -> file.descriptor().isPresent())
            .collect(Collectors.toMap(JarFileInfo::path, file -> file.descriptor().map(JarDescriptor::version).orElseThrow(), (a, b) -> a));
    }
}
