package dev.mikoto2000.rei;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;
import java.io.OutputStream;
import java.io.PrintStream;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.logging.LoggingApplicationListener;
import org.springframework.core.env.ConfigurableEnvironment;

/** Keeps Spring's raw startup errors out of appenders, including a custom logging configuration. */
final class StartupLogging implements AutoCloseable {
  private final LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
  private final TurboFilter guard =
      new TurboFilter() {
        @Override
        public FilterReply decide(
            Marker marker,
            Logger logger,
            Level level,
            String format,
            Object[] arguments,
            Throwable error) {
          return FilterReply.DENY;
        }
      };

  StartupLogging() {
    install();
  }

  void configure(SpringApplication application) {
    var listeners = new java.util.ArrayList<>(application.getListeners());
    listeners.removeIf(LoggingApplicationListener.class::isInstance);
    listeners.add(
        new LoggingApplicationListener() {
          @Override
          protected void initialize(ConfigurableEnvironment environment, ClassLoader loader) {
            // Boot and Logback can print configuration errors directly while resetting appenders.
            PrintStream out = System.out;
            PrintStream err = System.err;
            try (var discard = new PrintStream(OutputStream.nullOutputStream())) {
              System.setOut(discard);
              System.setErr(discard);
              super.initialize(environment, loader);
            } finally {
              install();
              System.setOut(out);
              System.setErr(err);
            }
          }
        });
    application.setListeners(listeners);
  }

  private void install() {
    var filters = context.getTurboFilterList();
    filters.remove(guard);
    // Run before any filter supplied by the logging configuration.
    filters.add(0, guard);
  }

  @Override
  public void close() {
    context.getTurboFilterList().remove(guard);
  }
}
