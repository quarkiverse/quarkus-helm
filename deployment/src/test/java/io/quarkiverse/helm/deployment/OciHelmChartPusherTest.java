package io.quarkiverse.helm.deployment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import io.quarkiverse.helm.deployment.utils.HelmTarArchiver;
import land.oras.ContainerRef;
import land.oras.Manifest;
import land.oras.Registry;
import land.oras.utils.Const;

@Testcontainers(disabledWithoutDocker = true)
class OciHelmChartPusherTest {

    private static final String TRANSFER_WORKER_THREAD_PREFIX = "layer-transfer-worker";

    @Container
    static final GenericContainer<?> REGISTRY = new GenericContainer<>("registry:2").withExposedPorts(5000);

    @TempDir
    Path tempDir;

    @Test
    void pushesChartAsHelmOciArtifact() throws Exception {
        File tarball = createChartTarball(tempDir, "myapp", "1.0.0+build.1");

        HelmChartUploader.pushToHelmRepository(tarball,
                HelmChartUploaderTest.repository(HelmRepositoryType.OCI, "oci://" + registryAddress() + "/charts/", null,
                        null));

        // `+` is not allowed in OCI tags, so it's replaced with `_` as `helm push` does
        ContainerRef ref = ContainerRef.parse(registryAddress() + "/charts/myapp:1.0.0_build.1");
        Registry registry = Registry.builder().defaults().withInsecure(true).build();
        Manifest manifest = registry.getManifest(ref);

        assertEquals(Const.HELM_CONFIG_MEDIA_TYPE, manifest.getConfig().getMediaType());
        assertEquals(1, manifest.getLayers().size());
        assertEquals(Const.HELM_CONTENT_MEDIA_TYPE, manifest.getLayers().get(0).getMediaType());
        assertEquals("myapp", manifest.getAnnotations().get(Const.ANNOTATION_TITLE));
        assertEquals("1.0.0+build.1", manifest.getAnnotations().get(Const.ANNOTATION_IMAGE_VERSION));
        assertEquals("My application", manifest.getAnnotations().get(Const.ANNOTATION_DESCRIPTION));

        String config = new String(registry.getBlob(ref.withDigest(manifest.getConfig().getDigest())),
                StandardCharsets.UTF_8);
        assertTrue(config.contains("\"name\":\"myapp\""), config);
        assertTrue(config.contains("\"version\":\"1.0.0+build.1\""), config);
    }

    /**
     * The push runs in a build JVM, so the threads oras-java starts to transfer the layers must not keep it alive.
     */
    @Test
    void transfersTheChartUsingDaemonThreads() throws Exception {
        File tarball = createChartTarball(tempDir, "myapp", "1.0.0");

        HelmChartUploader.pushToHelmRepository(tarball, repository());

        List<Thread> workers = Thread.getAllStackTraces().keySet().stream()
                .filter(thread -> thread.getName().startsWith(TRANSFER_WORKER_THREAD_PREFIX))
                .collect(Collectors.toList());
        assertFalse(workers.isEmpty(), "Expected oras-java to transfer the chart in a '" + TRANSFER_WORKER_THREAD_PREFIX
                + "' thread. If oras-java renamed its threads, update this test.");
        for (Thread worker : workers) {
            assertTrue(worker.isDaemon(), "The thread '" + worker.getName() + "' must be a daemon thread.");
        }
    }

    /**
     * `OciHelmChartPusher` doesn't shut down the executor of the `Registry`, which is only safe in long-running build JVMs
     * (e.g. mvnd or the Gradle daemon) because the default executor of oras-java (0.9.3+) releases its idle threads. If
     * this test fails after bumping oras-java, check whether the default executor still does it and, if not,
     * `OciHelmChartPusher` has to shut the executor down after the push.
     */
    @Test
    void defaultExecutorOfOrasJavaReleasesIdleThreads() {
        ThreadPoolExecutor executor = assertInstanceOf(ThreadPoolExecutor.class,
                Registry.builder().defaults().withInsecure(true).build().getExecutorService());

        assertTrue(executor.allowsCoreThreadTimeOut(), "Idle threads are never released");
        assertTrue(executor.getKeepAliveTime(TimeUnit.SECONDS) <= 60,
                "Idle threads are kept for " + executor.getKeepAliveTime(TimeUnit.SECONDS) + " seconds");
    }

    /**
     * Pushes the chart from a new JVM, as a build does, and expects it to exit on its own once the push is done.
     */
    @Test
    void jvmExitsOnItsOwnAfterPushing() throws Exception {
        File tarball = createChartTarball(tempDir, "myapp", "1.0.0");
        File output = tempDir.resolve("push.log").toFile();

        Process process = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"),
                "-Djava.util.logging.manager=org.jboss.logmanager.LogManager",
                PushMain.class.getName(), tarball.getAbsolutePath(), "oci://" + registryAddress() + "/charts")
                .redirectErrorStream(true)
                .redirectOutput(output)
                .start();
        try {
            assertTrue(process.waitFor(60, TimeUnit.SECONDS),
                    () -> "The JVM is still running after pushing the Helm chart. Output:\n" + read(output));
            assertEquals(0, process.exitValue(), () -> "Output:\n" + read(output));
        } finally {
            process.destroyForcibly();
        }

        Registry registry = Registry.builder().defaults().withInsecure(true).build();
        assertEquals(1, registry.getManifest(ContainerRef.parse(registryAddress() + "/charts/myapp:1.0.0")).getLayers().size());
    }

    /**
     * Entry point of the JVM started by {@link #jvmExitsOnItsOwnAfterPushing()}.
     */
    static final class PushMain {

        public static void main(String[] args) {
            HelmChartUploader.pushToHelmRepository(new File(args[0]),
                    HelmChartUploaderTest.repository(HelmRepositoryType.OCI, args[1], null, null));
        }
    }

    private static String read(File file) {
        try {
            return Files.readString(file.toPath());
        } catch (Exception e) {
            return "<couldn't read " + file + ": " + e + ">";
        }
    }

    private HelmRepository repository() {
        return HelmChartUploaderTest.repository(HelmRepositoryType.OCI, "oci://" + registryAddress() + "/charts", null, null);
    }

    private String registryAddress() {
        return REGISTRY.getHost() + ":" + REGISTRY.getMappedPort(5000);
    }

    static File createChartTarball(Path tempDir, String name, String version) throws Exception {
        Path chartDir = tempDir.resolve("chart").resolve(name);
        Files.createDirectories(chartDir.resolve("templates"));
        Files.writeString(chartDir.resolve("Chart.yaml"), """
                apiVersion: v2
                name: %s
                version: %s
                description: My application
                """.formatted(name, version));
        Files.writeString(chartDir.resolve("values.yaml"), "replicas: 1\n");
        Files.writeString(chartDir.resolve("templates").resolve("configmap.yaml"), """
                apiVersion: v1
                kind: ConfigMap
                metadata:
                  name: {{ .Chart.Name }}
                """);

        List<File> files;
        try (Stream<Path> paths = Files.walk(chartDir)) {
            files = paths.map(Path::toFile).collect(Collectors.toList());
        }
        File tarball = tempDir.resolve(name + "-" + version + ".tar.gz").toFile();
        return HelmTarArchiver.createTarBall(tarball, chartDir.getParent().toFile(), files, "tar.gz", null);
    }
}
