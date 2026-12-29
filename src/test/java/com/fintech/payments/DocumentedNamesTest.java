package com.fintech.payments;

import com.fintech.payments.bootstrap.PaymentsApplication;
import com.fintech.payments.bootstrap.PaymentsProperties;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.io.IOException;
import java.lang.reflect.RecordComponent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** An alert on a metric that does not exist never fires, and a misspelt setting is ignored without a word. */
@SpringBootTest(classes = PaymentsApplication.class, properties = "payments.demo.run=false")
class DocumentedNamesTest {
    /** These appear with the first command or call. */
    private static final Set<String> LATER = Set.of("payments.command", "payments.outside");

    @Autowired
    private MeterRegistry meters;

    @Test
    void everyMetricInTheReadmeExistsAndTheOtherWayRound() throws IOException {
        var measured = meters.getMeters().stream().map(meter -> meter.getId().getName())
                .filter(name -> name.startsWith("payments.")).collect(Collectors.toCollection(TreeSet::new));
        measured.addAll(LATER);

        assertEquals(measured, namesInTable("| Metric | Watch for |"));
    }

    @Test
    void everyMetricInTheReadmeHasAnAlertOrIsNamedAsOneWithout() throws IOException {
        var alerts = Files.readString(Path.of("ops/alerts.yml"));
        var exempt = Files.readString(Path.of("README.md")).lines().filter(line -> line.contains("There is no alert for")).findFirst().orElse("");

        assertEquals(List.of(), namesInTable("| Metric | Watch for |").stream()
                .filter(name -> !alerts.contains(name.replace('.', '_')) && !exempt.contains("`" + name + "`")).toList());
    }

    @Test
    void everySettingIsInTheReadme() throws IOException {
        var documented = namesInTable("| Property | Default | Meaning |");
        documented.addAll(namesInTable("| Property | Effect |"));
        var settings = new TreeSet<String>();
        collect("payments", PaymentsProperties.class, settings);

        assertEquals(Set.of(), settings.stream().filter(name -> documented.stream().noneMatch(name::equals)).collect(Collectors.toSet()));
        for (var name : documented) {
            assertTrue(settings.contains(name) || name.startsWith("payments.spanner.") || name.startsWith("payments.formance."),
                    name + " is documented and does not exist");
        }
    }

    private static void collect(String prefix, Class<?> settings, Set<String> into) {
        for (RecordComponent setting : settings.getRecordComponents()) {
            var name = prefix + "." + setting.getName().replaceAll("([A-Z])", "-$1").toLowerCase(Locale.ROOT);
            if (setting.getType().isRecord()) {
                collect(name, setting.getType(), into);
            } else {
                into.add(name);
            }
        }
    }

    /** The names in the first column of the table with this header. */
    private static TreeSet<String> namesInTable(String header) throws IOException {
        List<String> lines = Files.readAllLines(Path.of("README.md"));
        var names = new TreeSet<String>();
        for (var line : lines.subList(lines.indexOf(header) + 2, lines.size())) {
            if (!line.startsWith("|")) {
                break;
            }
            var name = Pattern.compile("`(payments\\.[a-z.-]+?)(?:\\.\\{[^}]*})?`").matcher(line.split("\\|")[1]);
            while (name.find()) {
                names.add(name.group(1));
            }
        }
        return names;
    }
}
