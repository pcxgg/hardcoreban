package sh.pcx.hardcoreban.velocity;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Driver;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import sh.pcx.hardcoreban.common.storage.DataSources;

/**
 * Loads the MySQL/MariaDB JDBC driver for the proxy, which ships none.
 *
 * <p>The plugin jar carries MariaDB Connector/J (LGPL-2.1-or-later; it speaks to MySQL and MariaDB
 * servers) as an unmodified jar of its own, {@code META-INF/libraries/<jar>}, never merged into or
 * relocated with the plugin's classes. At start-up it is copied to
 * {@code plugins/hardcoreban-velocity/libraries/} and loaded in a class loader of its own whose
 * parent is the JDK's platform loader, so no other plugin's driver classes are seen and none of
 * the plugin's classes are seen by it.
 *
 * <p>A jar the owner puts in {@code plugins/hardcoreban-velocity/driver/} is used instead: a newer
 * or modified MariaDB Connector/J (the LGPL's right to replace the library), or MySQL
 * Connector/J. When it holds none of {@link DataSources#MYSQL_DRIVERS}, the bundled one is used and
 * a warning says so.
 */
final class JdbcDriverLoader {

    /** The owner's own driver jar goes here (relative to the plugin's data folder). */
    static final String OWNER_FOLDER = "driver";
    /** Where the bundled jar is copied to before it is loaded; the plugin rewrites it. */
    static final String COPY_FOLDER = "libraries";
    /** Where the bundled jar sits in the plugin jar. */
    static final String BUNDLED_PATH = "META-INF/libraries/";

    /**
     * @param driver      the driver instance, for {@link DataSources#create} via SqlBanStorage
     * @param jar         the jar it came from
     * @param bundled     whether that is the bundled jar
     * @param classLoader its class loader; close it once the pool is closed
     */
    record Loaded(Driver driver, Path jar, boolean bundled, URLClassLoader classLoader) implements Closeable {

        /** One line for the console: which driver, from where, and how to replace it. */
        String describe() {
            String name = driver.getClass().getName();
            String version = driver.getMajorVersion() + "." + driver.getMinorVersion();
            if (bundled) {
                return "JDBC driver: the bundled MariaDB Connector/J (" + jar.getFileName() + ", LGPL-2.1-or-later,"
                        + " unmodified; see THIRD-PARTY-NOTICES.txt in the plugin jar). To use another, put its"
                        + " jar in plugins/hardcoreban-velocity/" + OWNER_FOLDER + "/.";
            }
            return "JDBC driver: " + name + " " + version + " from " + OWNER_FOLDER + "/" + jar.getFileName()
                    + " (instead of the bundled MariaDB Connector/J).";
        }

        @Override
        public void close() throws IOException {
            classLoader.close();
        }
    }

    private JdbcDriverLoader() {
    }

    /**
     * @param dataDirectory the plugin's data folder
     * @param resources     the loader that holds {@code META-INF/libraries/<bundledJar>} (the plugin's)
     * @param bundledJar    the bundled jar's file name
     * @param warn          receives what went wrong with the owner's jar
     * @throws IOException when the bundled jar is missing or cannot be copied or loaded
     */
    static Loaded load(Path dataDirectory, ClassLoader resources, String bundledJar, Consumer<String> warn)
            throws IOException {
        List<Path> ownJars = jars(dataDirectory.resolve(OWNER_FOLDER));
        if (!ownJars.isEmpty()) {
            Path own = ownJars.get(0);
            if (ownJars.size() > 1) {
                warn.accept(OWNER_FOLDER + "/ holds " + ownJars.size() + " jars; using " + own.getFileName()
                        + ". Keep only one driver there.");
            }
            try {
                Loaded loaded = loadFrom(own, false);
                if (loaded != null) {
                    return loaded;
                }
                warn.accept(OWNER_FOLDER + "/" + own.getFileName() + " holds none of the drivers "
                        + String.join(", ", DataSources.MYSQL_DRIVERS) + "; using the bundled MariaDB Connector/J.");
            } catch (IOException | RuntimeException | LinkageError e) {
                warn.accept(OWNER_FOLDER + "/" + own.getFileName() + " cannot be loaded (" + e
                        + "); using the bundled MariaDB Connector/J.");
            }
        }
        Path copy = copyBundled(dataDirectory.resolve(COPY_FOLDER), resources, bundledJar);
        Loaded loaded = loadFrom(copy, true);
        if (loaded == null) {
            throw new IOException(bundledJar + " in the plugin jar holds no JDBC driver; the plugin jar is damaged");
        }
        return loaded;
    }

    /** The jars directly in {@code folder}, by name; none when it does not exist. */
    static List<Path> jars(Path folder) throws IOException {
        List<Path> found = new ArrayList<>();
        if (!Files.isDirectory(folder)) {
            return found;
        }
        try (DirectoryStream<Path> files = Files.newDirectoryStream(folder)) {
            for (Path file : files) {
                if (Files.isRegularFile(file) && file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar")) {
                    found.add(file);
                }
            }
        }
        found.sort(null);
        return found;
    }

    /**
     * Copies the bundled jar to {@code folder} unless an identical copy is there, and removes the
     * copies of other versions an earlier plugin version left.
     */
    static Path copyBundled(Path folder, ClassLoader resources, String bundledJar) throws IOException {
        byte[] bytes;
        try (InputStream in = resources.getResourceAsStream(BUNDLED_PATH + bundledJar)) {
            if (in == null) {
                throw new IOException(BUNDLED_PATH + bundledJar + " is missing from the plugin jar; the plugin jar"
                        + " is damaged");
            }
            bytes = in.readAllBytes();
        }
        Files.createDirectories(folder);
        Path target = folder.resolve(bundledJar);
        if (!Files.isRegularFile(target) || !Arrays.equals(Files.readAllBytes(target), bytes)) {
            Path part = folder.resolve(bundledJar + ".part");
            Files.write(part, bytes);
            Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
        }
        for (Path old : jars(folder)) {
            if (!old.equals(target) && old.getFileName().toString().startsWith("mariadb-java-client-")) {
                Files.deleteIfExists(old);
            }
        }
        return target;
    }

    /** The first of {@link DataSources#MYSQL_DRIVERS} in {@code jar}, or null (the loader closed). */
    static Loaded loadFrom(Path jar, boolean bundled) throws IOException {
        URLClassLoader loader = new URLClassLoader("HardcoreBan JDBC driver", new URL[] {jar.toUri().toURL()},
                ClassLoader.getPlatformClassLoader());
        try {
            for (String name : DataSources.MYSQL_DRIVERS) {
                Class<?> type;
                try {
                    type = Class.forName(name, true, loader);
                } catch (ClassNotFoundException e) {
                    continue;
                }
                if (Driver.class.isAssignableFrom(type)) {
                    Driver driver = (Driver) type.getDeclaredConstructor().newInstance();
                    return new Loaded(driver, jar, bundled, loader);
                }
            }
        } catch (ReflectiveOperationException e) {
            loader.close();
            throw new IOException("cannot create the driver: " + e, e);
        } catch (RuntimeException | LinkageError e) {
            loader.close();
            throw e;
        }
        loader.close();
        return null;
    }
}
