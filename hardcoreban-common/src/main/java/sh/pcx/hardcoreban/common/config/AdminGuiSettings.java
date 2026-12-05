package sh.pcx.hardcoreban.common.config;

import java.util.ArrayList;
import java.util.List;
import sh.pcx.hardcoreban.common.time.BanDuration;
import sh.pcx.hardcoreban.common.time.DurationParser;

/**
 * The {@code admin-gui} section.
 *
 * @param stepsMs how far one click extends or shortens a ban, smallest first; 1 to 3 steps
 */
public record AdminGuiSettings(List<Long> stepsMs) {

    static final int MAX_STEPS = 3;

    static AdminGuiSettings read(ConfigReader reader) {
        List<BanDuration> defaults = List.of(DurationParser.parse("1h"), DurationParser.parse("1d"));
        List<Long> steps = new ArrayList<>();
        for (BanDuration step : reader.durationList("admin-gui.steps", defaults)) {
            if (step.isPermanent() || step.toMillis() <= 0) {
                reader.problem("admin-gui.steps: '" + step + "' is not a length of time, skipping it");
            } else if (!steps.contains(step.toMillis())) {
                steps.add(step.toMillis());
            }
        }
        if (steps.size() > MAX_STEPS) {
            reader.problem("admin-gui.steps: at most " + MAX_STEPS + " steps fit, using the first " + MAX_STEPS);
            steps = new ArrayList<>(steps.subList(0, MAX_STEPS));
        }
        if (steps.isEmpty()) {
            steps = new ArrayList<>(defaults.stream().map(BanDuration::toMillis).toList());
        }
        steps.sort(null);
        return new AdminGuiSettings(List.copyOf(steps));
    }
}
