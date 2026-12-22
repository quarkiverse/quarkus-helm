package io.quarkiverse.helm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Properties;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import picocli.CommandLine.ExitCode;

class GenerateTest {

    @TempDir
    Path projectRoot;

    @TempDir
    Path outputDir;

    @Test
    void shouldAlwaysEnableHelmAndSetTheOutputDirectory() {
        Properties properties = generate().getBuildSystemProperties(outputDir);

        assertEquals("true", properties.getProperty("quarkus.helm.enabled"));
        assertEquals(outputDir.toAbsolutePath().toString(), properties.getProperty("quarkus.helm.output-directory"));
    }

    @Test
    void shouldReadApplicationProperties() throws IOException {
        writeResource("application.properties", "quarkus.helm.name=from-properties\nquarkus.helm.enabled=false\n");

        Properties properties = generate().getBuildSystemProperties(outputDir);

        assertEquals("from-properties", properties.getProperty("quarkus.helm.name"));
        assertEquals("true", properties.getProperty("quarkus.helm.enabled"));
    }

    @Test
    void shouldReadApplicationYaml() throws IOException {
        writeResource("application.yaml", "quarkus:\n  helm:\n    name: from-yaml\n    version: 1.2.3\n");

        Properties properties = generate().getBuildSystemProperties(outputDir);

        assertEquals("from-yaml", properties.getProperty("quarkus.helm.name"));
        assertEquals("1.2.3", properties.getProperty("quarkus.helm.version"));
    }

    @Test
    void shouldReadApplicationYml() throws IOException {
        writeResource("application.yml", "quarkus:\n  helm:\n    name: from-yml\n");

        Properties properties = generate().getBuildSystemProperties(outputDir);

        assertEquals("from-yml", properties.getProperty("quarkus.helm.name"));
    }

    @Test
    void shouldPreferYamlOverApplicationProperties() throws IOException {
        writeResource("application.properties", "quarkus.helm.name=from-properties\nquarkus.helm.version=0.0.1\n");
        writeResource("application.yaml", "quarkus:\n  helm:\n    name: from-yaml\n");

        Properties properties = generate().getBuildSystemProperties(outputDir);

        assertEquals("from-yaml", properties.getProperty("quarkus.helm.name"));
        assertEquals("0.0.1", properties.getProperty("quarkus.helm.version"));
    }

    @Test
    void shouldNotFailWhenThereIsNoConfiguration() {
        Properties properties = generate().getBuildSystemProperties(outputDir);

        assertNull(properties.getProperty("quarkus.helm.name"));
    }

    @Test
    void shouldFailWhenThereIsNoProject() {
        assertEquals(ExitCode.SOFTWARE, generate().call());
    }

    @Test
    void shouldFailWhenTheGradleProjectIsNotCompiled() throws IOException {
        Files.writeString(projectRoot.resolve("build.gradle"), "");

        assertEquals(ExitCode.SOFTWARE, generate().call());
    }

    private Generate generate() {
        Generate generate = new Generate() {
            @Override
            protected Path getWorkingDirectory() {
                return projectRoot;
            }
        };
        generate.generationPath = Optional.of(outputDir.toString());
        return generate;
    }

    private void writeResource(String name, String content) throws IOException {
        Path resources = projectRoot.resolve("src").resolve("main").resolve("resources");
        Files.createDirectories(resources);
        Files.writeString(resources.resolve(name), content);
    }
}
