package io.quarkiverse.helm.tests.kubernetes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Paths;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import io.dekorate.utils.Serialization;
import io.dekorate.utils.Strings;

public class KubernetesFullIT {

    private static final String CHART_NAME = "my-chart";
    private static final String ROOT_CONFIG_NAME = "app";

    @Test
    public void shouldHelmManifestsBeGenerated() throws IOException {
        assertNotNull(getResourceAsStream("Chart.yaml"));
        assertNotNull(getResourceAsStream("values.yaml"));
        assertNotNull(getResourceAsStream("LICENSE"));
        assertNotNull(getResourceAsStream("README.md"));
        assertNotNull(getResourceAsStream("requirements.yml"));
        assertNotNull(getResourceAsStream("values.schema.json"));
        assertNotNull(getResourceAsStream("values-dev.yaml"));
        assertNotNull(getResourceAsStream("templates/deployment.yaml"));
        assertTrue(Strings.read(getResourceAsStream("templates/deployment.yaml"))
                .contains(Strings.read(KubernetesFullIT.class.getResourceAsStream("/expected-livenessProbe.yaml"))));
        assertTrue(Strings.read(getResourceAsStream("templates/deployment.yaml"))
                .contains(Strings.read(KubernetesFullIT.class.getResourceAsStream("/expected-startupProbe.yaml"))));
        assertTrue(Strings.read(getResourceAsStream("templates/deployment.yaml"))
                .contains(Strings.read(KubernetesFullIT.class.getResourceAsStream("/expected-readinessProbe.yaml"))));
        assertNotNull(getResourceAsStream("templates/NOTES.txt"));
        assertNotNull(getResourceAsStream("crds/crontabs.stable.example.com.yaml"));
    }

    @Test
    public void chartsShouldContainExpectedData() throws IOException {
        Map<String, Object> chart = Serialization.yamlMapper()
                .readValue(getResourceAsStream("Chart.yaml"), Map.class);
        assertNotNull(chart, "Chart.yaml is null!");

        assertNotNull(chart.containsKey("annotations"), "Does not contain `annotations` from the user Charts.yml!");
        assertEquals(CHART_NAME, chart.get("name"), "The name was not replaced with the generated value!");
    }

    @Test
    public void valuesShouldContainExpectedData() throws IOException {
        Map<String, Object> values = Serialization.yamlMapper()
                .readValue(getResourceAsStream("values.yaml"), Map.class);
        assertNotNull(values, "Values is null!");

        assertNotNull(values.containsKey(ROOT_CONFIG_NAME), "Does not contain `" + ROOT_CONFIG_NAME + "`");
        assertNotNull(values.get(ROOT_CONFIG_NAME) instanceof Map, "Value `" + ROOT_CONFIG_NAME + "` is not a map!");

        // Rootless properties
        assertEquals("rootless-property", values.get("prop"));

        // App
        Map<String, Object> app = (Map<String, Object>) values.get(ROOT_CONFIG_NAME);
        // Should contain image
        assertEquals("registry.com/name:version", app.get("image"));
        // Should contain replicas
        assertEquals(3, app.get("replicas"));
        // Should NOT contain not-found: as this property is ignored
        assertNull(app.get("notFound"));
        // Should contain number
        assertEquals(12, app.get("typesNumber"));
        // Should contain boolean
        assertEquals(true, app.get("typesBool"));
        // Should contain overridden value
        assertEquals("override-host-in-helm", app.get("host"));
        // Should contain foo
        assertEquals("bar", app.get("foo"));
        // Should add properties set as conditions in dependencies
        assertEquals(true, app.get("dependencyBeEnabled"));
        // Should contain "my-prop" because validation is disabled
        assertEquals("test", app.get("my-prop"));

        Map<String, Object> dependencyA = (Map<String, Object>) values.get("depA");
        // Should have properties from custom values.yaml file
        assertEquals("hi!", dependencyA.get("prop"));
        // Properties with spaces
        assertEquals("-Xms1g -Xmx1g", dependencyA.get("java-opts"));

        // Envs:
        Map<String, Object> envs = (Map<String, Object>) app.get("envs");
        // Should contain system property OVERRIDE_PATH
        assertEquals("", envs.get("OVERRIDE_PATH"));
        // Should contain system property OVERRIDE_PART1 which is one part of an existing property
        assertEquals("", envs.get("OVERRIDE_PART1"));
        // Should contain system property OVERRIDE_PART2 which is one part with default value of an existing property
        assertEquals("default", envs.get("OVERRIDE_PART2"));
        // Should contain system property OVERRIDE_PORT which value is specified
        // using "quarkus.kubernetes.env.vars.OVERRIDE_PORT=8081"
        assertEquals("8081", envs.get("OVERRIDE_PORT"));
        // Should parse the nested properties accordingly
        assertEquals("nestedValue", envs.get("PARENT_PROPERTY"));
        assertEquals("nestedValue", envs.get("NESTED_PROPERTY"));
        // Build time properties should not be mapped
        assertNull(envs.get("BUILD_TIME_PROPERTY"));
        // Should not create a nested app property
        assertNull(envs.get(ROOT_CONFIG_NAME));
        // Should not create not-allowed properties
        assertNull(envs.get("not-allowed-property"));
        assertNull(envs.get("notAllowedProperty"));
        // Should not create properties that are already part of the application properties
        assertNull(envs.get("simple_property"));
        // Should not create a system properties for an existing values file
        assertNull(envs.get("depA"));
        // Should not map the env vars from a Secret or ConfigMap key, as the value is the name of the key
        assertNull(envs.get("FROM_SECRET"));
        assertNull(envs.get("FROM_CONFIGMAP"));
    }

    @Test
    public void valuesShouldContainExpectedDataInDevProfile() throws IOException {
        Map<String, Object> values = Serialization.yamlMapper()
                .readValue(getResourceAsStream("values-dev.yaml"),
                        Map.class);
        assertNotNull(values, "Values is null!");

        assertNotNull(values.containsKey(ROOT_CONFIG_NAME), "Does not contain `" + ROOT_CONFIG_NAME + "`");
        assertNotNull(values.get(ROOT_CONFIG_NAME) instanceof Map, "Value `" + ROOT_CONFIG_NAME + "` is not a map!");
        Map<String, Object> helmExampleValues = (Map<String, Object>) values.get(ROOT_CONFIG_NAME);

        // Should contain image
        assertNotNull(helmExampleValues.get("image"));
        // Should contain replicas
        assertEquals(3, helmExampleValues.get("replicas"));
        // Should NOT contain not-found: as this property is ignored
        assertNull(helmExampleValues.get("notFound"));
        // Should contain foo with the value from properties
        assertEquals("Only for DEV!", helmExampleValues.get("foo"));
    }

    @Test
    @EnabledIfSystemProperty(named = "test-system-properties", matches = "true")
    public void valuesShouldContainDataFromSystem() throws IOException {
        Map<String, Object> values = Serialization.yamlMapper()
                .readValue(getResourceAsStream("values.yaml"), Map.class);
        assertNotNull(values, "Values is null!");
        Map<String, Object> helmExampleValues = (Map<String, Object>) values.get(ROOT_CONFIG_NAME);
        Map<String, Object> envs = (Map<String, Object>) helmExampleValues.get("envs");
        // Should use system properties
        assertEquals("foo", envs.get("FROM_SYSTEM_PROPERTY"));
        assertEquals("bar", envs.get("FROM_SYSTEM_ENV"));
    }

    @Test
    public void shouldCreateMissingFieldsWhenPathStartsWithFilter() throws IOException {
        String deployment = Strings.read(getResourceAsStream("templates/deployment.yaml"));
        assertTrue(deployment.contains("restartPolicy: {{ .Values.app.restartPolicy }}"),
                "Missing field from values was not created. Actual content:\n" + deployment);
        assertTrue(deployment.contains("checksum/config: {{ .Values.app.restartPolicy | sha256sum }}"),
                "Missing field from expressions was not created. Actual content:\n" + deployment);
        // Paths that don't start with a filter don't create missing fields by default
        assertFalse(deployment.contains("created-without-filter"),
                "Missing field should not be created without filter. Actual content:\n" + deployment);

        Map<String, Object> values = Serialization.yamlMapper()
                .readValue(getResourceAsStream("values.yaml"), Map.class);
        Map<String, Object> app = (Map<String, Object>) values.get(ROOT_CONFIG_NAME);
        assertEquals("Always", app.get("restartPolicy"));
    }

    // see: https://github.com/quarkiverse/quarkus-helm/issues/334
    @Test
    public void shouldApplyExpressionToAllThePaths() throws IOException {
        String deployment = Strings.read(getResourceAsStream("templates/deployment.yaml"));
        assertTrue(deployment.contains("helm-release-name: {{ .Release.Name }}"),
                "Expression was not applied to the Deployment path. Actual content:\n" + deployment);

        String service = Strings.read(getResourceAsStream("templates/service.yaml"));
        assertTrue(service.contains("helm-release-name: {{ .Release.Name }}"),
                "Expression was not applied to the Service path. Actual content:\n" + service);
    }

    @Test
    public void shouldAddNewAnnotationToService() throws IOException {
        String service = Strings.read(getResourceAsStream("templates/service.yaml"));
        assertTrue(service.contains("networking.istio.io/exportTo: {{ .Values.app.exportTo }}"),
                "Missing annotation was not created in the Service. Actual content:\n" + service);

        Map<String, Object> values = Serialization.yamlMapper()
                .readValue(getResourceAsStream("values.yaml"), Map.class);
        Map<String, Object> app = (Map<String, Object>) values.get(ROOT_CONFIG_NAME);
        assertEquals("istio-system", app.get("exportTo"));
    }

    private final InputStream getResourceAsStream(String file) throws FileNotFoundException {
        return new FileInputStream(Paths.get("target", "helm", "kubernetes").resolve(CHART_NAME).resolve(file).toFile());
    }
}
