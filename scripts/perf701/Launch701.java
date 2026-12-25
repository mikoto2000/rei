import java.io.PrintWriter;
import java.util.ArrayList;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;

public class Launch701 {
  public static void main(String[] args) {
    var request =
        LauncherDiscoveryRequestBuilder.request()
            .filters(org.junit.platform.launcher.EngineFilter.includeEngines("junit-jupiter"));
    var expected = new ArrayList<String>();
    for (String selector : args) {
      var parts = selector.split("\\|", -1);
      var method = DiscoverySelectors.selectMethod(parts[0]);
      if (parts.length == 1) {
        request.selectors(method);
      } else if (parts.length == 3) {
        request.selectors(DiscoverySelectors.selectIteration(method, Integer.parseInt(parts[1])));
        expected.add(parts[2]);
      } else {
        throw new IllegalArgumentException("Invalid test selector");
      }
    }
    var names = new ArrayList<String>();
    var summary = new SummaryGeneratingListener();
    LauncherFactory.create()
        .execute(
            request.build(),
            summary,
            new TestExecutionListener() {
              @Override
              public void executionStarted(TestIdentifier test) {
                if (test.isTest()) names.add(test.getDisplayName());
              }
            });
    var result = summary.getSummary();
    var out = new PrintWriter(System.out, true);
    names.forEach(out::println);
    result.printTo(out);
    result.printFailuresTo(out);
    if (result.getTotalFailureCount() > 0
        || result.getTestsSucceededCount() == 0
        || result.getTestsFoundCount() != result.getTestsSucceededCount()
        || !expected.stream()
            .allMatch(
                name ->
                    names.stream()
                        .anyMatch(
                            label ->
                                label.endsWith(" " + name)
                                    || label.endsWith(" = \"" + name + "\"")))) {
      System.exit(1);
    }
  }
}
