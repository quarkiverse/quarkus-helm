package io.quarkiverse.helm.tests.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

public class GenerateIT {

    private static final Path CLI = Paths.get("target", "cli", "quarkus-helm-cli.jar");

    @Test
    public void shouldGenerateHelmChartWithoutUsingTheExtension() throws IOException, InterruptedException {
        // This module does not use the Quarkus Helm extension: the CLI adds it on the fly.
        Path chartDir = generate(Paths.get(""), Paths.get("target", "generated-helm"), "generated-by-cli");

        String chart = Files.readString(chartDir.resolve("Chart.yaml"));
        assertTrue(chart.contains("version: 1.2.3"), "Unexpected chart: " + chart);
    }

    @Test
    public void shouldGenerateHelmChartWhenUsingTheExtension() throws IOException, InterruptedException {
        generate(Paths.get("..", "helm-kubernetes-minimal"), Paths.get("target", "generated-helm-with-extension"),
                "quarkus-helm-integration-tests-kubernetes-minimal");
    }

    static Path generate(Path projectDir, Path outputDir, String chartName) throws IOException, InterruptedException {
        Process process = new ProcessBuilder(Paths.get(System.getProperty("java.home"), "bin", "java").toString(),
                "-jar", CLI.toAbsolutePath().toString(), "generate", outputDir.toAbsolutePath().toString())
                .directory(projectDir.toAbsolutePath().toFile())
                .redirectErrorStream(true)
                .start();
        String output = new String(process.getInputStream().readAllBytes());
        assertTrue(process.waitFor(1, TimeUnit.MINUTES), "The generate command did not finish. Output was: " + output);
        assertEquals(0, process.exitValue(), "The generate command failed. Output was: " + output);

        Path chartDir = outputDir.toAbsolutePath().resolve("kubernetes").resolve(chartName);
        assertTrue(output.contains(chartDir.toString()), "Unexpected output: " + output);

        String chart = Files.readString(chartDir.resolve("Chart.yaml"));
        assertTrue(chart.contains("name: " + chartName), "Unexpected chart: " + chart);
        assertTrue(Files.exists(chartDir.resolve("values.yaml")));
        assertTrue(Files.exists(chartDir.resolve("templates").resolve("deployment.yaml")));
        assertTrue(Files.exists(chartDir.resolve("templates").resolve("service.yaml")));
        assertTrue(Files.exists(chartDir.resolve("templates").resolve("NOTES.txt")));
        return chartDir;
    }
}
