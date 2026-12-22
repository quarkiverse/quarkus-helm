package io.quarkiverse.helm.tests.kubernetes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.dekorate.utils.Serialization;

public class KubernetesWithCrdsIT {

    private static final String CHART_NAME = "my-chart-with-crds";
    private static final String ROOT_CONFIG_NAME = "app";
    private static final String CRD_FILE = "crontabs.stable.example.com.yaml";

    @Test
    public void shouldWriteCrdsIntoFilesDirectory() throws IOException {
        assertFalse(Files.exists(chart("crds")), "The CRDs should not be in the crds directory!");
        assertTrue(Files.exists(chart("files", "crds", CRD_FILE)), "The CRD is not in the files/crds directory!");
        assertEquals(Files.readString(Paths.get("src", "main", "helm", "crds", CRD_FILE)),
                Files.readString(chart("files", "crds", CRD_FILE)), "The CRD should be copied unchanged!");
    }

    @Test
    public void shouldGenerateCrdsTemplate() throws IOException {
        String template = Files.readString(chart("templates", "crds.yaml"));
        assertTrue(template.startsWith("{{- if dig \"app\" \"crds\" \"install\" true .Values.AsMap }}"),
                "The CRDs template is not wrapped in the if statement. Actual content:\n" + template);
        assertTrue(template.contains(".Files.Glob \"files/crds/*.{yml,yaml}\""),
                "The CRDs template does not load the CRDs from the files directory. Actual content:\n" + template);
        assertTrue(template.contains("\"helm.sh/resource-policy\" \"keep\""),
                "The CRDs template does not add the keep policy. Actual content:\n" + template);
    }

    @Test
    public void valuesShouldContainCrdsInstallFlag() throws IOException {
        Map<String, Object> values = Serialization.yamlMapper()
                .readValue(chart("values.yaml").toFile(), Map.class);
        assertNotNull(values, "Values is null!");

        Map<String, Object> app = (Map<String, Object>) values.get(ROOT_CONFIG_NAME);
        Map<String, Object> crds = (Map<String, Object>) app.get("crds");
        assertNotNull(crds, "Does not contain `crds`!");
        assertEquals(true, crds.get("install"));

        assertTrue(Files.readString(chart("README.md")).contains("`app.crds.install`"),
                "The README does not document the `app.crds.install` property!");
        assertTrue(Files.readString(chart("values.schema.json")).contains("\"crds\""),
                "The values schema does not contain the `crds` property!");
    }

    private static Path chart(String first, String... more) {
        return Paths.get("target", "helm", "kubernetes").resolve(CHART_NAME).resolve(Paths.get(first, more));
    }
}
