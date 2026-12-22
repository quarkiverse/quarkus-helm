package io.quarkiverse.helm.tests.cli;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.stream.Stream;

import org.gradle.tooling.GradleConnector;
import org.gradle.tooling.ProjectConnection;
import org.junit.jupiter.api.Test;

public class GenerateGradleIT {

    private static final String CHART_NAME = "generated-by-cli-gradle";
    private static final Path GRADLE_PROJECT = Paths.get("src", "test", "gradle");

    @Test
    public void shouldGenerateHelmChartWhenUsingTheExtension() throws IOException, InterruptedException {
        Path projectDir = createGradleProject("gradle-with-extension", true);

        GenerateIT.generate(projectDir, projectDir.resolve("charts"), CHART_NAME);
    }

    @Test
    public void shouldGenerateHelmChartWithoutUsingTheExtension() throws IOException, InterruptedException {
        // The CLI adds the extension on the fly, using the Gradle wrapper of the project.
        Path projectDir = createGradleProject("gradle-without-extension", false);

        GenerateIT.generate(projectDir, projectDir.resolve("charts"), CHART_NAME);
    }

    /**
     * Copy the Gradle project into the target directory and compile it. The Gradle wrapper is also generated, because
     * the CLI needs it to add the extension on the fly.
     */
    private static Path createGradleProject(String name, boolean useHelmExtension) throws IOException {
        Path projectDir = Paths.get("target", name).toAbsolutePath();
        try (Stream<Path> files = Files.walk(GRADLE_PROJECT)) {
            files.forEach(source -> {
                try {
                    Path target = projectDir.resolve(GRADLE_PROJECT.relativize(source).toString());
                    if (Files.isDirectory(source)) {
                        Files.createDirectories(target);
                    } else {
                        Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
                    }
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        }
        Files.writeString(projectDir.resolve("gradle.properties"),
                "quarkusVersion=" + System.getProperty("quarkus.version") + System.lineSeparator()
                        + "quarkusHelmVersion=" + System.getProperty("quarkus-helm.version") + System.lineSeparator()
                        + "useHelmExtension=" + useHelmExtension + System.lineSeparator());

        try (ProjectConnection connection = GradleConnector.newConnector().forProjectDirectory(projectDir.toFile())
                .connect()) {
            connection.newBuild().forTasks("wrapper", "classes").run();
        }
        assertTrue(Files.exists(projectDir.resolve("gradlew")), "The Gradle wrapper was not generated");
        return projectDir;
    }
}
