package sh.pcx.hardcoreban.velocity;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The proxy's JDBC driver: the real MariaDB Connector/J jar the plugin bundles (the build passes
 * its path), loaded from a copy in a class loader of its own, or the owner's jar from driver/.
 */
class JdbcDriverLoaderTest {

    static final String MARIADB = "org.mariadb.jdbc.Driver";

    @TempDir
    Path dataDirectory;
    @TempDir
    Path pluginJar;

    private final List<String> warnings = new ArrayList<>();
    private final List<AutoCloseable> toClose = new ArrayList<>();
    private Path driverJar;
    private String driverName;
    private ClassLoader resources;

    /** The bundled driver jar, as the build resolved it. */
    static Path realDriverJar() {
        String path = System.getProperty("hardcoreban.test.driverJar");
        if (path == null) {
            throw new IllegalStateException("hardcoreban.test.driverJar is not set; run the tests through Gradle");
        }
        return Path.of(path);
    }

    @BeforeEach
    void pluginJarWithTheDriver() throws IOException {
        driverJar = realDriverJar();
        driverName = driverJar.getFileName().toString();
        // Stands in for the plugin jar: META-INF/libraries/<driver jar>.
        Path libraries = pluginJar.resolve(JdbcDriverLoader.BUNDLED_PATH);
        Files.createDirectories(libraries);
        Files.copy(driverJar, libraries.resolve(driverName));
        URLClassLoader loader = new URLClassLoader(new URL[] {pluginJar.toUri().toURL()}, null);
        toClose.add(loader);
        resources = loader;
    }

    @AfterEach
    void close() throws Exception {
        for (AutoCloseable closeable : toClose) {
            closeable.close();
        }
    }

    private JdbcDriverLoader.Loaded load() throws IOException {
        JdbcDriverLoader.Loaded loaded = JdbcDriverLoader.load(dataDirectory, resources, driverName, warnings::add);
        toClose.add(loaded);
        return loaded;
    }

    @Test
    void theBundledMariadbDriverIsLoadedFromACopyInALoaderOfItsOwn() throws Exception {
        JdbcDriverLoader.Loaded loaded = load();

        assertEquals(MARIADB, loaded.driver().getClass().getName());
        assertTrue(loaded.bundled());
        Path copy = dataDirectory.resolve(JdbcDriverLoader.COPY_FOLDER).resolve(driverName);
        assertEquals(copy, loaded.jar());
        // Unmodified: the copy is the published artifact, byte for byte.
        assertArrayEquals(Files.readAllBytes(driverJar), Files.readAllBytes(copy));
        assertTrue(loaded.describe().contains("bundled MariaDB Connector/J (" + driverName), loaded.describe());
        assertTrue(loaded.describe().contains("plugins/hardcoreban-velocity/driver/"), loaded.describe());
        assertTrue(warnings.isEmpty(), warnings.toString());
    }

    @Test
    void theDriversLoaderSeesNeitherThePluginNorOtherDrivers() throws Exception {
        JdbcDriverLoader.Loaded loaded = load();
        ClassLoader driverLoader = loaded.driver().getClass().getClassLoader();

        assertNotSame(getClass().getClassLoader(), driverLoader);
        assertThrows(ClassNotFoundException.class,
                () -> Class.forName(JdbcDriverLoader.class.getName(), false, driverLoader));
        // Nor does the plugin see the driver's classes: nothing of MariaDB is merged into it.
        assertThrows(ClassNotFoundException.class, () -> Class.forName(MARIADB, false, getClass().getClassLoader()));
    }

    @Test
    void aChangedOrOldCopyIsReplaced() throws Exception {
        Path folder = dataDirectory.resolve(JdbcDriverLoader.COPY_FOLDER);
        Files.createDirectories(folder);
        Files.writeString(folder.resolve(driverName), "damaged");
        Files.writeString(folder.resolve("mariadb-java-client-1.0.0.jar"), "an older version");
        Files.writeString(folder.resolve("other.txt"), "not ours");

        load();

        assertArrayEquals(Files.readAllBytes(driverJar), Files.readAllBytes(folder.resolve(driverName)));
        assertFalse(Files.exists(folder.resolve("mariadb-java-client-1.0.0.jar")));
        assertTrue(Files.exists(folder.resolve("other.txt")));
    }

    @Test
    void theOwnersDriverInTheDriverFolderIsUsedInstead() throws Exception {
        Path own = dataDirectory.resolve(JdbcDriverLoader.OWNER_FOLDER);
        Files.createDirectories(own);
        Files.copy(driverJar, own.resolve("my-driver.jar"));

        JdbcDriverLoader.Loaded loaded = load();

        assertFalse(loaded.bundled());
        assertEquals(own.resolve("my-driver.jar"), loaded.jar());
        assertEquals(MARIADB, loaded.driver().getClass().getName());
        assertTrue(loaded.describe().contains("from driver/my-driver.jar (instead of the bundled"), loaded.describe());
        assertFalse(Files.exists(dataDirectory.resolve(JdbcDriverLoader.COPY_FOLDER)), "the bundled jar was copied anyway");
    }

    @Test
    void anOwnersJarWithoutADriverFallsBackToTheBundledOneWithAWarning() throws Exception {
        Path own = dataDirectory.resolve(JdbcDriverLoader.OWNER_FOLDER);
        Files.createDirectories(own);
        try (OutputStream out = Files.newOutputStream(own.resolve("a.jar")); ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("readme.txt"));
            zip.write("no driver here".getBytes());
            zip.closeEntry();
        }
        Files.copy(driverJar, own.resolve("b.jar"));

        JdbcDriverLoader.Loaded loaded = load();

        assertTrue(loaded.bundled());
        assertEquals(2, warnings.size(), warnings.toString());
        assertTrue(warnings.get(0).contains("holds 2 jars; using a.jar"), warnings.get(0));
        assertTrue(warnings.get(1).contains("driver/a.jar holds none of the drivers"), warnings.get(1));
    }

    @Test
    void aPluginJarWithoutTheDriverIsReportedAsDamaged() throws Exception {
        IOException error = assertThrows(IOException.class,
                () -> JdbcDriverLoader.load(dataDirectory, resources, "mariadb-java-client-0.0.0.jar", warnings::add));

        assertTrue(error.getMessage().contains("missing from the plugin jar"), error.getMessage());
    }
}
