package com.jaspersoft.jrsctl.ops.db;

import com.jaspersoft.jrsctl.core.engine.CancellationToken;
import com.jaspersoft.jrsctl.core.secrets.Secret;
import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * {@link JdbcConnector} backed by a {@link URLClassLoader} over the driver directory and {@link
 * ServiceLoader} discovery of {@code java.sql.Driver}. Invariants: the loader's parent is the
 * platform loader, so the driver never sees jrsctl's own classes; the loader is closed together
 * with the connection; auto-commit stays at the driver default because the hotfix contract makes no
 * transactional promise (spec §8.1).
 */
public final class DefaultJdbcConnector implements JdbcConnector {

  /** Seconds to wait for a connection before the attempt is abandoned. */
  static final int CONNECT_TIMEOUT_SECONDS = 30;

  /** Seconds a probe query may run. */
  static final int QUERY_TIMEOUT_SECONDS = 60;

  /** Seconds one script statement may run; schema and data loads are legitimately slow. */
  static final int STATEMENT_TIMEOUT_SECONDS = 3600;

  /** How often a running statement looks at the cancellation token. */
  private static final long CANCEL_POLL_MILLIS = 200;

  @Override
  public Session connect(
      Path driverDir, String url, Optional<String> username, Optional<Secret> password)
      throws JdbcException {
    List<URL> jars;
    try {
      jars = jars(driverDir);
    } catch (IOException e) {
      throw new JdbcException(
          JdbcException.Kind.IO, "cannot list " + driverDir + ": " + e.getMessage(), e);
    }
    if (jars.isEmpty()) {
      throw new JdbcException(JdbcException.Kind.NO_DRIVER_JARS, "no *.jar in " + driverDir);
    }
    URLClassLoader loader =
        new URLClassLoader(jars.toArray(new URL[0]), ClassLoader.getPlatformClassLoader());
    try {
      Optional<Driver> driver = driverFor(loader, url);
      if (driver.isEmpty()) {
        closeQuietly(loader);
        throw new JdbcException(
            JdbcException.Kind.NO_MATCHING_DRIVER, "no driver in " + driverDir + " accepts " + url);
      }
      Connection connection = open(driver.get(), url, username, password);
      return new DefaultSession(loader, connection);
    } catch (JdbcException e) {
      closeQuietly(loader);
      throw e;
    }
  }

  private static Connection open(
      Driver driver, String url, Optional<String> username, Optional<Secret> password)
      throws JdbcException {
    Properties props = new Properties();
    username.ifPresent(u -> props.setProperty("user", u));
    // best effort: drivers ignore properties they do not know; connectWithin is the guarantee
    props.setProperty("connectTimeout", String.valueOf(CONNECT_TIMEOUT_SECONDS));
    props.setProperty("loginTimeout", String.valueOf(CONNECT_TIMEOUT_SECONDS));
    try {
      if (password.isPresent()) {
        char[] chars = password.get().chars();
        try {
          props.setProperty("password", new String(chars));
        } finally {
          Arrays.fill(chars, '\0');
        }
      }
      Connection connection = connectWithin(driver, url, props);
      if (connection == null) {
        throw new JdbcException(
            JdbcException.Kind.CONNECT_FAILED, driver.getClass().getName() + " refused " + url);
      }
      return connection;
    } catch (SQLException e) {
      throw new JdbcException(
          JdbcException.Kind.CONNECT_FAILED, "cannot connect to " + url + ": " + e.getMessage(), e);
    } finally {
      props.clear();
    }
  }

  /**
   * Runs {@code driver.connect} on a daemon thread and gives up after the connect timeout: not
   * every driver honours a timeout property, and none lets a caller interrupt a connect that waits
   * on a silent host. An abandoned attempt that completes later is closed.
   */
  private static Connection connectWithin(Driver driver, String url, Properties props)
      throws SQLException, JdbcException {
    FutureTask<Connection> attempt = new FutureTask<>(() -> driver.connect(url, props));
    Thread thread = new Thread(attempt, "jrsctl-jdbc-connect");
    thread.setDaemon(true);
    thread.start();
    try {
      return attempt.get(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    } catch (TimeoutException e) {
      attempt.cancel(true);
      throw new JdbcException(
          JdbcException.Kind.CONNECT_FAILED,
          "no answer from " + url + " within " + CONNECT_TIMEOUT_SECONDS + " seconds");
    } catch (InterruptedException e) {
      attempt.cancel(true);
      Thread.currentThread().interrupt();
      throw new JdbcException(
          JdbcException.Kind.CONNECT_FAILED, "interrupted while connecting to " + url);
    } catch (ExecutionException e) {
      if (e.getCause() instanceof SQLException sql) {
        throw sql;
      }
      throw new JdbcException(
          JdbcException.Kind.CONNECT_FAILED, "cannot connect to " + url + ": " + e.getCause(), e);
    }
  }

  private static List<URL> jars(Path dir) throws IOException {
    List<URL> urls = new ArrayList<>();
    try (DirectoryStream<Path> children = Files.newDirectoryStream(dir, "*.jar")) {
      for (Path jar : children) {
        try {
          urls.add(jar.toUri().toURL());
        } catch (MalformedURLException e) {
          throw new IOException("cannot address " + jar, e);
        }
      }
    }
    urls.sort((a, b) -> a.toString().compareTo(b.toString()));
    return urls;
  }

  private static Optional<Driver> driverFor(ClassLoader loader, String url) {
    try {
      for (Driver driver : ServiceLoader.load(Driver.class, loader)) {
        try {
          if (driver.acceptsURL(url)) {
            return Optional.of(driver);
          }
        } catch (SQLException e) {
          // a driver that cannot even parse the URL is not the one we want
        }
      }
    } catch (ServiceConfigurationError e) {
      return Optional.empty();
    }
    return Optional.empty();
  }

  private static void closeQuietly(URLClassLoader loader) {
    try {
      loader.close();
    } catch (IOException e) {
      // nothing left to release
    }
  }

  private static final class DefaultSession implements Session {
    private final URLClassLoader loader;
    private final Connection connection;
    private volatile CancellationToken token = new CancellationToken();

    DefaultSession(URLClassLoader loader, Connection connection) {
      this.loader = loader;
      this.connection = connection;
    }

    @Override
    public void bind(CancellationToken cancel) {
      this.token = cancel;
    }

    @Override
    public String product() {
      try {
        return connection.getMetaData().getDatabaseProductName()
            + " "
            + connection.getMetaData().getDatabaseProductVersion();
      } catch (SQLException e) {
        return "unknown database";
      }
    }

    @Override
    public boolean queryHasRow(String sql) throws JdbcException {
      try (Statement statement = connection.createStatement()) {
        statement.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
        try (Watch unused = watch(statement);
            ResultSet rs = statement.executeQuery(sql)) {
          return rs.next();
        }
      } catch (SQLException e) {
        throw new JdbcException(
            JdbcException.Kind.SQL_FAILED, "query failed: " + e.getMessage(), e);
      }
    }

    @Override
    public void executeStatement(String statement) throws JdbcException {
      try (Statement s = connection.createStatement()) {
        s.setQueryTimeout(STATEMENT_TIMEOUT_SECONDS);
        try (Watch unused = watch(s)) {
          s.execute(statement);
        }
      } catch (SQLException e) {
        throw new JdbcException(
            JdbcException.Kind.SQL_FAILED, "statement failed: " + e.getMessage(), e);
      }
    }

    /** Cancels {@code statement} from a daemon thread once the token fires; closed when done. */
    private Watch watch(Statement statement) {
      Watch watch = new Watch();
      CancellationToken cancel = token;
      Thread thread =
          new Thread(
              () -> {
                while (!watch.done) {
                  if (cancel.isCancelled()) {
                    try {
                      statement.cancel();
                    } catch (SQLException e) {
                      // the statement already ended or the driver cannot cancel; the timeout stays
                    }
                    return;
                  }
                  try {
                    Thread.sleep(CANCEL_POLL_MILLIS);
                  } catch (InterruptedException e) {
                    return;
                  }
                }
              },
              "jrsctl-jdbc-cancel");
      thread.setDaemon(true);
      watch.thread = thread;
      thread.start();
      return watch;
    }

    @Override
    public void close() throws JdbcException {
      try (URLClassLoader unused = loader) {
        connection.close();
      } catch (SQLException e) {
        throw new JdbcException(
            JdbcException.Kind.CONNECT_FAILED, "cannot close connection: " + e.getMessage(), e);
      } catch (IOException e) {
        throw new JdbcException(
            JdbcException.Kind.IO, "cannot release the driver loader: " + e.getMessage(), e);
      }
    }
  }

  private static final class Watch implements AutoCloseable {
    volatile boolean done;
    Thread thread;

    @Override
    public void close() {
      done = true;
      thread.interrupt();
    }
  }
}
