package io.quarkiverse.helm.deployment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.dekorate.ConfigReference;
import io.dekorate.project.BuildInfo;
import io.dekorate.project.Project;
import io.dekorate.utils.Serialization;

public class QuarkusHelmWriterSessionListenerTest {

    @TempDir
    Path tempDir;

    private Project buildProject(Path root) {
        return new Project(root, "", "", "",
                new BuildInfo("test-app", "1.0.0", "jar", "maven", "3.8", null, null, null));
    }

    @Test
    public void shouldApplyExpressionsToAdditionalTemplates() throws IOException {
        QuarkusHelmWriterSessionListener listener = new QuarkusHelmWriterSessionListener();

        String chartName = "test-chart";
        Path inputDir = tempDir.resolve("input");
        Path outputDir = tempDir.resolve("output");
        Files.createDirectories(inputDir);
        Files.createDirectories(outputDir);

        Project project = buildProject(inputDir);

        HelmChartConfig helmConfig = new TestHelmChartConfig(chartName, inputDir);

        Map<String, byte[]> generatedFiles = buildGeneratedFiles();
        Map<String, byte[]> additionalTemplates = buildAdditionalTemplates();

        listener.writeHelmFiles(
                chartName,
                project,
                helmConfig,
                Collections.emptyList(),
                inputDir,
                outputDir,
                generatedFiles,
                additionalTemplates,
                Collections.emptyMap(),
                Collections.emptyList());

        Path clusterRoleBindingFile = outputDir.resolve(chartName).resolve("templates").resolve("clusterrolebinding.yaml");
        assertTrue(Files.exists(clusterRoleBindingFile),
                "ClusterRoleBinding template file should exist");

        String content = Files.readString(clusterRoleBindingFile);
        assertTrue(content.contains("{{ .Release.Namespace }}-my-cluster-role"),
                "The roleRef.name in the ClusterRoleBinding should be updated by the expression. Actual content:\n" + content);
        assertFalse(content.contains("name: my-cluster-role\n"),
                "The original roleRef.name should have been replaced. Actual content:\n" + content);
    }

    @Test
    public void shouldWriteRawContentWhenAdditionalTemplateIsNotParseableYaml() throws IOException {
        QuarkusHelmWriterSessionListener listener = new QuarkusHelmWriterSessionListener();

        String chartName = "test-chart-unparseable";
        Path inputDir = tempDir.resolve("input2");
        Path outputDir = tempDir.resolve("output2");
        Files.createDirectories(inputDir);
        Files.createDirectories(outputDir);

        Project project = buildProject(inputDir);

        HelmChartConfig helmConfig = new TestHelmChartConfig(chartName, inputDir);

        Map<String, byte[]> generatedFiles = buildGeneratedFiles();

        Map<String, byte[]> additionalTemplates = new LinkedHashMap<>();
        additionalTemplates.put("_helpers.tpl", "{{- define \"test.helper\" -}}test{{- end }}".getBytes());

        listener.writeHelmFiles(
                chartName,
                project,
                helmConfig,
                Collections.emptyList(),
                inputDir,
                outputDir,
                generatedFiles,
                additionalTemplates,
                Collections.emptyMap(),
                Collections.emptyList());

        Path helpersFile = outputDir.resolve(chartName).resolve("templates").resolve("_helpers.tpl");
        assertTrue(Files.exists(helpersFile),
                "Helper template file should exist");

        String content = Files.readString(helpersFile);
        assertTrue(content.contains("{{- define \"test.helper\" -}}test{{- end }}"),
                "Unparseable additional template should be written as-is. Actual content:\n" + content);
    }

    // see: https://github.com/wanaku-ai/wanaku/issues/1376
    @Test
    public void shouldApplyExpressionsToHelmTemplate() throws IOException {
        QuarkusHelmWriterSessionListener listener = new QuarkusHelmWriterSessionListener();

        String chartName = "test-chart-helm";
        Path inputDir = tempDir.resolve("input-helm");
        Path outputDir = tempDir.resolve("output-helm");
        Files.createDirectories(inputDir);
        Files.createDirectories(outputDir);

        Project project = buildProject(inputDir);

        HelmChartConfig helmConfig = new TestHelmChartConfig(chartName, inputDir, true);

        Map<String, byte[]> generatedFiles = buildGeneratedFiles();

        // Template Helm com {{ }} - simulando template do JOSDK
        Map<String, byte[]> additionalTemplates = new LinkedHashMap<>();
        String helmTemplate = "apiVersion: rbac.authorization.k8s.io/v1\n" +
                "kind: ClusterRoleBinding\n" +
                "metadata:\n" +
                "  name: {{ .Chart.Name }}-crd-validating-role-binding\n" +
                "roleRef:\n" +
                "  kind: ClusterRole\n" +
                "  apiGroup: rbac.authorization.k8s.io\n" +
                "  name: {{ $.Release.Namespace }}-josdk-crd-validating-cluster-role\n" +
                "subjects:\n" +
                "  - kind: ServiceAccount\n" +
                "    name: {{ .Chart.Name }}\n" +
                "    namespace: {{ .Release.Namespace }}\n";
        additionalTemplates.put("validating-clusterrolebinding.yaml", helmTemplate.getBytes());

        listener.writeHelmFiles(
                chartName,
                project,
                helmConfig,
                Collections.emptyList(),
                inputDir,
                outputDir,
                generatedFiles,
                additionalTemplates,
                Collections.emptyMap(),
                Collections.emptyList());

        Path outputFile = outputDir.resolve(chartName).resolve("templates").resolve("validating-clusterrolebinding.yaml");
        assertTrue(Files.exists(outputFile), "Helm template file should exist");

        String resultContent = Files.readString(outputFile);
        assertTrue(resultContent.contains("name: {{ .Release.Namespace }}-my-custom-cluster-role"),
                "The roleRef.name should be updated by the expression. Actual content:\n" + resultContent);
        assertTrue(resultContent.contains("{{ .Chart.Name }}-crd-validating-role-binding"),
                "Original Helm template directives should be preserved. Actual content:\n" + resultContent);
        assertTrue(resultContent.contains("namespace: {{ .Release.Namespace }}"),
                "Other Helm directives should be preserved. Actual content:\n" + resultContent);
    }

    @Test
    public void shouldHonorPathConditionsInConditionalHelmTemplates() throws IOException {
        QuarkusHelmWriterSessionListener listener = new QuarkusHelmWriterSessionListener();

        String chartName = "test-chart-conditions";
        Path inputDir = tempDir.resolve("input-conditions");
        Path outputDir = tempDir.resolve("output-conditions");
        Files.createDirectories(inputDir);
        Files.createDirectories(outputDir);

        Project project = buildProject(inputDir);

        Map<String, ExpressionConfig> expressions = new LinkedHashMap<>();
        // Must not be applied anywhere: no document is named wanaku-router-crd-validating-role-binding
        expressions.put("0", expression(
                "(kind == ClusterRoleBinding && metadata.name == wanaku-router-crd-validating-role-binding).metadata.name",
                "{{ .Release.Namespace }}-wanaku-router-crd-validating-role-binding"));
        // Must only be applied to the RoleBinding branch
        expressions.put("1", expression(
                "(kind == RoleBinding && metadata.name == wanaku-service-catalog-role-binding).roleRef.name",
                "{{ .Release.Namespace }}-wanaku-service-catalog-cluster-role"));
        // Must only be applied to the ClusterRoleBinding branch
        expressions.put("2", expression(
                "(kind == ClusterRoleBinding).metadata.name",
                "{{ .Release.Namespace }}-wanaku-service-catalog-role-binding"));

        HelmChartConfig helmConfig = new TestHelmChartConfig(chartName, inputDir, expressions);

        // Conditional multi-branch template, as generated by the quarkus-operator-sdk for each controller
        String helmTemplate = "{{ if eq $.Values.app.envs.NAMESPACES \"JOSDK_WATCH_CURRENT\" }}\n" +
                "apiVersion: rbac.authorization.k8s.io/v1\n" +
                "kind: RoleBinding\n" +
                "metadata:\n" +
                "  name: wanaku-service-catalog-role-binding\n" +
                "  namespace: {{ .Release.Namespace }}\n" +
                "roleRef:\n" +
                "  kind: ClusterRole\n" +
                "  apiGroup: rbac.authorization.k8s.io\n" +
                "  name: wanaku-service-catalog-cluster-role\n" +
                "subjects:\n" +
                "  - kind: ServiceAccount\n" +
                "    name: wanaku-operator\n" +
                "{{ else }}\n" +
                "apiVersion: rbac.authorization.k8s.io/v1\n" +
                "kind: ClusterRoleBinding\n" +
                "metadata:\n" +
                "  name: wanaku-service-catalog-role-binding\n" +
                "roleRef:\n" +
                "  kind: ClusterRole\n" +
                "  apiGroup: rbac.authorization.k8s.io\n" +
                "  name: wanaku-service-catalog-cluster-role\n" +
                "subjects:\n" +
                "  - kind: ServiceAccount\n" +
                "    name: wanaku-operator\n" +
                "{{ end }}\n";
        Map<String, byte[]> additionalTemplates = new LinkedHashMap<>();
        additionalTemplates.put("wanaku-service-catalog-crd-role-binding.yaml", helmTemplate.getBytes());

        listener.writeHelmFiles(
                chartName,
                project,
                helmConfig,
                Collections.emptyList(),
                inputDir,
                outputDir,
                buildGeneratedFiles(),
                additionalTemplates,
                Collections.emptyMap(),
                Collections.emptyList());

        Path outputFile = outputDir.resolve(chartName).resolve("templates")
                .resolve("wanaku-service-catalog-crd-role-binding.yaml");
        assertTrue(Files.exists(outputFile), "Additional template file should exist");

        String content = Files.readString(outputFile);
        assertFalse(content.contains("wanaku-router-crd-validating-role-binding"),
                "An expression whose metadata.name condition matches no document must not be applied. Actual content:\n"
                        + content);
        assertTrue(content.contains("name: {{ .Release.Namespace }}-wanaku-service-catalog-cluster-role"),
                "The roleRef.name of the RoleBinding branch should be rewritten. Actual content:\n" + content);
        assertTrue(content.contains("name: wanaku-service-catalog-role-binding\n"),
                "The metadata.name of the RoleBinding branch must not be rewritten. Actual content:\n" + content);
        assertTrue(content.contains("name: {{ .Release.Namespace }}-wanaku-service-catalog-role-binding"),
                "The metadata.name of the ClusterRoleBinding branch should be rewritten. Actual content:\n" + content);
        assertTrue(content.contains("name: wanaku-service-catalog-cluster-role\n"),
                "The roleRef.name of the ClusterRoleBinding branch must not be rewritten. Actual content:\n" + content);
        assertTrue(content.contains("{{ if eq $.Values.app.envs.NAMESPACES \"JOSDK_WATCH_CURRENT\" }}"),
                "Helm control-flow directives should be preserved. Actual content:\n" + content);
        assertTrue(content.contains("{{ end }}"),
                "Helm control-flow directives should be preserved. Actual content:\n" + content);
    }

    // see: https://github.com/quarkiverse/quarkus-helm/issues/334
    @Test
    public void shouldApplyExpressionToAllThePaths() throws IOException {
        QuarkusHelmWriterSessionListener listener = new QuarkusHelmWriterSessionListener();

        String chartName = "test-chart-paths";
        Path inputDir = tempDir.resolve("input-paths");
        Path outputDir = tempDir.resolve("output-paths");
        Files.createDirectories(inputDir);
        Files.createDirectories(outputDir);

        Project project = buildProject(inputDir);

        Map<String, ExpressionConfig> expressions = new LinkedHashMap<>();
        expressions.put("releaseName", expression(
                null,
                List.of("(kind == Service).metadata.name",
                        "(kind == Service).metadata.labels.'app.kubernetes.io/instance'",
                        "(kind == Service).spec.selector.'app.kubernetes.io/instance'",
                        // Does not match the resource, so it must be ignored
                        "(kind == Deployment).metadata.name"),
                "{{ .Release.Name }}"));

        HelmChartConfig helmConfig = new TestHelmChartConfig(chartName, inputDir, expressions);

        String plainYaml = "apiVersion: v1\n" +
                "kind: Service\n" +
                "metadata:\n" +
                "  name: my-service\n" +
                "  labels:\n" +
                "    app.kubernetes.io/instance: my-instance\n" +
                "spec:\n" +
                "  selector:\n" +
                "    app.kubernetes.io/instance: my-instance\n";
        String helmTemplate = "apiVersion: v1\n" +
                "kind: Service\n" +
                "metadata:\n" +
                "  name: my-templated-service\n" +
                "  namespace: {{ .Release.Namespace }}\n";
        Map<String, byte[]> additionalTemplates = new LinkedHashMap<>();
        additionalTemplates.put("my-service.yaml", plainYaml.getBytes());
        additionalTemplates.put("my-templated-service.yaml", helmTemplate.getBytes());

        listener.writeHelmFiles(
                chartName,
                project,
                helmConfig,
                Collections.emptyList(),
                inputDir,
                outputDir,
                buildGeneratedFiles(),
                additionalTemplates,
                Collections.emptyMap(),
                Collections.emptyList());

        Path templatesDir = outputDir.resolve(chartName).resolve("templates");

        // Plain YAML: applied via YAMLPath
        String content = Files.readString(templatesDir.resolve("my-service.yaml"));
        assertTrue(content.contains("name: {{ .Release.Name }}"),
                "The expression should be applied to the first of the 'paths'. Actual content:\n" + content);
        assertFalse(content.contains("my-instance"),
                "The expression should be applied to all the 'paths'. Actual content:\n" + content);
        assertEquals(3, content.split(java.util.regex.Pattern.quote("{{ .Release.Name }}"), -1).length - 1,
                "The expression should be applied three times. Actual content:\n" + content);

        // Helm template: applied via string replacement
        String templatedContent = Files.readString(templatesDir.resolve("my-templated-service.yaml"));
        assertTrue(templatedContent.contains("name: {{ .Release.Name }}"),
                "The expression should be applied to the Helm template. Actual content:\n" + templatedContent);
        assertFalse(templatedContent.contains("my-templated-service"),
                "The original name should have been replaced. Actual content:\n" + templatedContent);
    }

    // see: https://github.com/quarkiverse/quarkus-helm/issues/334
    @Test
    public void shouldFailWhenExpressionDoesNotDefineAnyPath() throws IOException {
        QuarkusHelmWriterSessionListener listener = new QuarkusHelmWriterSessionListener();

        String chartName = "test-chart-no-paths";
        Path inputDir = tempDir.resolve("input-no-paths");
        Path outputDir = tempDir.resolve("output-no-paths");
        Files.createDirectories(inputDir);
        Files.createDirectories(outputDir);

        Project project = buildProject(inputDir);

        Map<String, ExpressionConfig> expressions = new LinkedHashMap<>();
        expressions.put("releaseName", expression(null, null, "{{ .Release.Name }}"));

        HelmChartConfig helmConfig = new TestHelmChartConfig(chartName, inputDir, expressions);

        IllegalStateException exception = assertThrows(IllegalStateException.class, () -> listener.writeHelmFiles(
                chartName,
                project,
                helmConfig,
                Collections.emptyList(),
                inputDir,
                outputDir,
                buildGeneratedFiles(),
                Collections.emptyMap(),
                Collections.emptyMap(),
                Collections.emptyList()));
        assertTrue(exception.getMessage().contains("quarkus.helm.expressions.releaseName.paths"),
                "The error should point to the misconfigured expression. Actual message: " + exception.getMessage());
    }

    // see: https://github.com/quarkiverse/quarkus-helm/issues/334
    @Test
    public void shouldFailWhenExpressionDefinesBothPathAndPaths() throws IOException {
        QuarkusHelmWriterSessionListener listener = new QuarkusHelmWriterSessionListener();

        String chartName = "test-chart-path-and-paths";
        Path inputDir = tempDir.resolve("input-path-and-paths");
        Path outputDir = tempDir.resolve("output-path-and-paths");
        Files.createDirectories(inputDir);
        Files.createDirectories(outputDir);

        Project project = buildProject(inputDir);

        Map<String, ExpressionConfig> expressions = new LinkedHashMap<>();
        expressions.put("releaseName", expression(
                "(kind == Service).metadata.name",
                List.of("(kind == Deployment).metadata.name"),
                "{{ .Release.Name }}"));

        HelmChartConfig helmConfig = new TestHelmChartConfig(chartName, inputDir, expressions);

        IllegalStateException exception = assertThrows(IllegalStateException.class, () -> listener.writeHelmFiles(
                chartName,
                project,
                helmConfig,
                Collections.emptyList(),
                inputDir,
                outputDir,
                buildGeneratedFiles(),
                Collections.emptyMap(),
                Collections.emptyMap(),
                Collections.emptyList()));
        assertTrue(exception.getMessage().contains("Set only one of them"),
                "The error should explain the misconfiguration. Actual message: " + exception.getMessage());
    }

    // see: https://github.com/quarkiverse/quarkus-helm/issues/462
    @Test
    public void shouldNotLeakProfileValuesIntoOtherValuesFilesWhenUsingMaps() throws IOException {
        QuarkusHelmWriterSessionListener listener = new QuarkusHelmWriterSessionListener();

        String chartName = "test-chart-values-map";
        Path inputDir = tempDir.resolve("input-values-map");
        Path outputDir = tempDir.resolve("output-values-map");
        Files.createDirectories(inputDir);
        Files.createDirectories(outputDir);

        // Custom per-profile values file overriding one of the map entries
        Files.writeString(inputDir.resolve("values.dev.yaml"),
                "app:\n" +
                        "  ingress:\n" +
                        "    annotations:\n" +
                        "      \"alb.ingress.kubernetes.io/certificate-arn\": dev-certificate-arn\n");

        Project project = buildProject(inputDir);

        Map<String, String> annotations = new LinkedHashMap<>();
        annotations.put("alb.ingress.kubernetes.io/certificate-arn", "CHANGE_ME");
        annotations.put("alb.ingress.kubernetes.io/scheme", "internal");

        Map<String, ValueReferenceConfig> valueReferences = new LinkedHashMap<>();
        valueReferences.put("ingress.annotations", valueReference(null, null, annotations));
        // placeholder value so that the "dev" profile (and hence values.dev.yaml) is generated
        valueReferences.put("env_dev.profile", valueReference("dev", "dev", Collections.emptyMap()));

        HelmChartConfig helmConfig = new TestHelmChartConfig(chartName, inputDir) {
            @Override
            public Map<String, ValueReferenceConfig> values() {
                return valueReferences;
            }
        };

        listener.writeHelmFiles(
                chartName,
                project,
                helmConfig,
                Collections.emptyList(),
                inputDir,
                outputDir,
                buildGeneratedFiles(),
                Collections.emptyMap(),
                Collections.emptyMap(),
                Collections.emptyList());

        String prodValues = Files.readString(outputDir.resolve(chartName).resolve("values.yaml"));
        assertTrue(prodValues.contains("CHANGE_ME"),
                "The values.yaml file should keep the default map values. Actual content:\n" + prodValues);
        assertFalse(prodValues.contains("dev-certificate-arn"),
                "Values from the dev profile should not leak into values.yaml. Actual content:\n" + prodValues);

        String devValues = Files.readString(outputDir.resolve(chartName).resolve("values.dev.yaml"));
        assertTrue(devValues.contains("dev-certificate-arn"),
                "The values.dev.yaml file should contain the profile override. Actual content:\n" + devValues);
        assertTrue(devValues.contains("internal"),
                "The values.dev.yaml file should inherit the remaining map values. Actual content:\n" + devValues);
    }

    // see: https://github.com/quarkiverse/quarkus-helm/issues/462
    @Test
    public void shouldNotSplitDottedKeysFromCustomValuesFile() throws IOException {
        QuarkusHelmWriterSessionListener listener = new QuarkusHelmWriterSessionListener();

        String chartName = "test-chart-dotted-keys";
        Path inputDir = tempDir.resolve("input-dotted-keys");
        Path outputDir = tempDir.resolve("output-dotted-keys");
        Files.createDirectories(inputDir);
        Files.createDirectories(outputDir);

        // Custom values file using map keys that contain dots (Kubernetes annotations)
        Files.writeString(inputDir.resolve("values.yaml"),
                "app:\n" +
                        "  ingress:\n" +
                        "    annotations:\n" +
                        "      alb.ingress.kubernetes.io/backend-protocol: HTTP\n" +
                        "      kubernetes.io/ingress.class: alb\n" +
                        "  replicas: 3\n");

        Project project = buildProject(inputDir);

        HelmChartConfig helmConfig = new TestHelmChartConfig(chartName, inputDir);

        listener.writeHelmFiles(
                chartName,
                project,
                helmConfig,
                Collections.emptyList(),
                inputDir,
                outputDir,
                buildGeneratedFiles(),
                Collections.emptyMap(),
                Collections.emptyMap(),
                Collections.emptyList());

        String values = Files.readString(outputDir.resolve(chartName).resolve("values.yaml"));
        assertTrue(values.contains("alb.ingress.kubernetes.io/backend-protocol"),
                "Annotation keys with dots should be preserved as-is. Actual content:\n" + values);
        assertTrue(values.contains("kubernetes.io/ingress.class"),
                "Annotation keys with dots should be preserved as-is. Actual content:\n" + values);
        assertFalse(values.contains("alb:"),
                "Annotation keys with dots should not be split into nested maps. Actual content:\n" + values);
        assertTrue(values.contains("replicas: 3"),
                "Nested properties without dotted keys should keep working. Actual content:\n" + values);
    }

    // see: https://github.com/quarkiverse/quarkus-helm/issues/454
    @Test
    public void shouldNotMapEnvVarsFromSecretOrConfigMapKeysIntoValues() throws IOException {
        QuarkusHelmWriterSessionListener listener = new QuarkusHelmWriterSessionListener();

        String chartName = "test-chart-env-mapping";
        Path inputDir = tempDir.resolve("input-env-mapping");
        Path outputDir = tempDir.resolve("output-env-mapping");
        Files.createDirectories(inputDir);
        Files.createDirectories(outputDir);

        Project project = buildProject(inputDir);

        HelmChartConfig helmConfig = new TestHelmChartConfig(chartName, inputDir);

        String deploymentYaml = "apiVersion: apps/v1\n" +
                "kind: Deployment\n" +
                "metadata:\n" +
                "  name: test-app\n" +
                "spec:\n" +
                "  template:\n" +
                "    spec:\n" +
                "      containers:\n" +
                "        - name: test-app\n" +
                "          image: test-app:latest\n" +
                "          env:\n" +
                "            - name: PLAIN\n" +
                "              value: foobar\n" +
                "            - name: FROM_SECRET\n" +
                "              valueFrom:\n" +
                "                secretKeyRef:\n" +
                "                  key: secret-key\n" +
                "                  name: test-secret\n" +
                "            - name: FROM_CONFIGMAP\n" +
                "              valueFrom:\n" +
                "                configMapKeyRef:\n" +
                "                  key: configmap-key\n" +
                "                  name: test-configmap\n";
        Map<String, byte[]> generatedFiles = new LinkedHashMap<>();
        generatedFiles.put("kubernetes.yml", deploymentYaml.getBytes());

        // Dekorate provides a reference to the `value` field of the env var using the Secret/ConfigMap key as value
        List<ConfigReference> valueReferencesFromDecorators = List.of(
                envValueReference("PLAIN", "foobar"),
                envValueReference("FROM_SECRET", "secret-key"),
                envValueReference("FROM_CONFIGMAP", "configmap-key"));

        listener.writeHelmFiles(
                chartName,
                project,
                helmConfig,
                valueReferencesFromDecorators,
                inputDir,
                outputDir,
                generatedFiles,
                Collections.emptyMap(),
                Collections.emptyMap(),
                Collections.emptyList());

        String values = Files.readString(outputDir.resolve(chartName).resolve("values.yaml"));
        assertTrue(values.contains("PLAIN: foobar"),
                "The env var with a plain value should be mapped into values.yaml. Actual content:\n" + values);
        assertFalse(values.contains("FROM_SECRET"),
                "The env var from a Secret key should not be mapped into values.yaml. Actual content:\n" + values);
        assertFalse(values.contains("FROM_CONFIGMAP"),
                "The env var from a ConfigMap key should not be mapped into values.yaml. Actual content:\n" + values);

        String deployment = Files.readString(outputDir.resolve(chartName).resolve("templates").resolve("deployment.yaml"));
        assertTrue(deployment.contains("{{ .Values.app.envs.PLAIN | quote }}"),
                "The env var with a plain value should use the value from values.yaml. Actual content:\n" + deployment);
        assertTrue(deployment.contains("key: secret-key") && deployment.contains("name: test-secret"),
                "The secretKeyRef should not be modified. Actual content:\n" + deployment);
        assertTrue(deployment.contains("key: configmap-key") && deployment.contains("name: test-configmap"),
                "The configMapKeyRef should not be modified. Actual content:\n" + deployment);
    }

    private static ConfigReference envValueReference(String name, String value) {
        return new ConfigReference.Builder(ConfigReference.joinProperties("envs." + name),
                "(metadata.name == test-app).spec.template.spec.containers.(name == test-app).env.(name == " + name
                        + ").value")
                .withValue(value)
                .build();
    }

    @Test
    public void shouldNotAddRootAliasToRootlessPropertiesInValuesSchema() throws IOException {
        QuarkusHelmWriterSessionListener listener = new QuarkusHelmWriterSessionListener();

        String chartName = "schema-rootless";
        Path inputDir = tempDir.resolve("input-" + chartName);
        Path outputDir = tempDir.resolve("output-" + chartName);
        Files.createDirectories(inputDir);
        Files.createDirectories(outputDir);
        // a property from the user "values.yaml" file is already at the right place
        Files.writeString(inputDir.resolve("values.yaml"), "global:\n  flag: true\n");

        Map<String, ValueReferenceConfig> valueReferences = new LinkedHashMap<>();
        valueReferences.put("@.rootless", valueReference("rootless-value", null, Collections.emptyMap()));
        valueReferences.put("rooted", valueReference("rooted-value", null, Collections.emptyMap()));

        HelmChartConfig helmConfig = new TestHelmChartConfig(chartName, inputDir) {
            @Override
            public Map<String, ValueReferenceConfig> values() {
                return valueReferences;
            }

            @Override
            public boolean createValuesSchemaFile() {
                return true;
            }
        };

        listener.writeHelmFiles(
                chartName,
                buildProject(inputDir),
                helmConfig,
                Collections.emptyList(),
                inputDir,
                outputDir,
                buildGeneratedFiles(),
                Collections.emptyMap(),
                Collections.emptyMap(),
                Collections.emptyList());

        Map<String, Object> properties = readValuesSchemaProperties(outputDir.resolve(chartName));
        assertTrue(properties.containsKey("rootless"),
                "The rootless property should be at the top level of the schema. Actual properties: " + properties);
        assertTrue(properties.containsKey("global"),
                "The property of the user values.yaml file should be at the top level of the schema. Actual properties: "
                        + properties);

        Map<String, Object> app = schemaProperties(properties, "app");
        assertEquals(Set.of("rooted"), app.keySet(),
                "Only the properties under the root alias should be under 'app' in the schema");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> readValuesSchemaProperties(Path chartDir) throws IOException {
        Map<String, Object> schema = Serialization.yamlMapper().readValue(chartDir.resolve("values.schema.json").toFile(),
                Map.class);
        return (Map<String, Object>) schema.get("properties");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> schemaProperties(Map<String, Object> properties, String name) {
        Map<String, Object> property = (Map<String, Object>) properties.get(name);
        assertTrue(property != null, "Missing '" + name + "' in the schema. Actual properties: " + properties);
        return (Map<String, Object>) property.get("properties");
    }

    // see: https://github.com/quarkiverse/quarkus-helm/issues/572
    @Test
    public void shouldWriteCRDsIntoCrdsDirectoryByDefault() throws IOException {
        Path chartDir = writeChartWithCRDs("crds-default", new TestHelmChartConfig("crds-default", tempDir));

        assertTrue(Files.exists(chartDir.resolve("crds").resolve("generated.example.com-v1.yml")),
                "The generated CRD should be in the crds directory");
        assertTrue(Files.exists(chartDir.resolve("crds").resolve("user.example.com.yaml")),
                "The user CRD should be in the crds directory");
        assertFalse(Files.exists(chartDir.resolve("files")), "The files directory should not exist");
        assertFalse(Files.exists(chartDir.resolve("templates").resolve("crds.yaml")),
                "The CRDs template should not be generated");
        assertFalse(Files.readString(chartDir.resolve("values.yaml")).contains("crds"),
                "The crds.install value should not be generated");
    }

    @Test
    public void shouldWriteCRDsAsTemplates() throws IOException {
        Path chartDir = writeChartWithCRDs("crds-templates",
                new TestHelmChartConfig("crds-templates", tempDir).withCrds(CrdsMode.TEMPLATES, true));

        assertFalse(Files.exists(chartDir.resolve("crds")), "The crds directory should not exist");
        Path crdsDir = chartDir.resolve("files").resolve("crds");
        assertTrue(Files.readString(crdsDir.resolve("generated.example.com-v1.yml")).contains("{{ not a template }}"),
                "The generated CRD should be copied unchanged");
        assertTrue(Files.exists(crdsDir.resolve("user.example.com.yaml")), "The user CRD should be in the files directory");

        String template = Files.readString(chartDir.resolve("templates").resolve("crds.yaml"));
        assertTrue(
                template.startsWith("{{- if dig \"app\" \"crds\" \"install\" true .Values.AsMap }}" + System.lineSeparator()),
                "The CRDs template should be wrapped in the if statement. Actual content:\n" + template);
        assertTrue(template.contains(".Files.Glob \"files/crds/*.{yml,yaml}\""),
                "The CRDs template should load the CRDs from the files directory. Actual content:\n" + template);
        assertTrue(template.contains("\"helm.sh/resource-policy\" \"keep\""),
                "The CRDs template should add the keep policy. Actual content:\n" + template);

        String values = Files.readString(chartDir.resolve("values.yaml"));
        assertTrue(values.contains("crds:") && values.contains("install: true"),
                "The crds.install value should be generated. Actual content:\n" + values);
    }

    // see: https://github.com/quarkiverse/quarkus-helm/issues/605
    @Test
    public void shouldUseCustomPropertyToInstallCRDs() throws IOException {
        String chartName = "crds-custom-property";
        Path chartDir = writeChartWithCRDs(chartName, new TestHelmChartConfig(chartName, tempDir) {
            @Override
            public boolean createValuesSchemaFile() {
                return true;
            }
        }.withCrds(CrdsMode.TEMPLATES, true).withCrdsProperty("@.crds.enabled"));

        String template = Files.readString(chartDir.resolve("templates").resolve("crds.yaml"));
        assertTrue(template.startsWith("{{- if dig \"crds\" \"enabled\" true .Values.AsMap }}" + System.lineSeparator()),
                "The CRDs template should use the custom property without the root alias. Actual content:\n" + template);

        Map<String, Object> values = Serialization.yamlMapper().readValue(chartDir.resolve("values.yaml").toFile(), Map.class);
        assertEquals(Map.of("enabled", true), values.get("crds"),
                "The custom property should be at the top level of the values. Actual content: " + values);
        assertFalse(Files.readString(chartDir.resolve("values.yaml")).contains("install"),
                "The default crds.install value should not be generated");

        Map<String, Object> properties = readValuesSchemaProperties(chartDir);
        assertEquals(Set.of("enabled"), schemaProperties(properties, "crds").keySet(),
                "The custom property should be at the top level of the schema. Actual properties: " + properties);
        assertFalse(properties.containsKey("app"),
                "The custom property should not be under the root alias in the schema. Actual properties: " + properties);
    }

    @Test
    public void shouldUseCustomPropertyUnderRootAliasToInstallCRDs() throws IOException {
        String chartName = "crds-custom-nested-property";
        Path chartDir = writeChartWithCRDs(chartName,
                new TestHelmChartConfig(chartName, tempDir).withCrds(CrdsMode.TEMPLATES, true).withCrdsProperty("installCRDs"));

        String template = Files.readString(chartDir.resolve("templates").resolve("crds.yaml"));
        assertTrue(template.startsWith("{{- if dig \"app\" \"installCRDs\" true .Values.AsMap }}" + System.lineSeparator()),
                "The CRDs template should use the custom property under the root alias. Actual content:\n" + template);

        Map<String, Object> values = Serialization.yamlMapper().readValue(chartDir.resolve("values.yaml").toFile(), Map.class);
        assertEquals(Map.of("installCRDs", true), values.get("app"),
                "The custom property should be under the root alias in the values. Actual content: " + values);
    }

    @Test
    public void shouldNotKeepCRDsWhenKeepIsDisabled() throws IOException {
        Path chartDir = writeChartWithCRDs("crds-no-keep",
                new TestHelmChartConfig("crds-no-keep", tempDir).withCrds(CrdsMode.TEMPLATES, false));

        String template = Files.readString(chartDir.resolve("templates").resolve("crds.yaml"));
        assertFalse(template.contains("helm.sh/resource-policy"),
                "The CRDs template should not add the keep policy. Actual content:\n" + template);
    }

    @Test
    public void shouldNotGenerateCRDsTemplateWhenThereAreNoCRDs() throws IOException {
        QuarkusHelmWriterSessionListener listener = new QuarkusHelmWriterSessionListener();

        String chartName = "crds-none";
        Path inputDir = tempDir.resolve("input-" + chartName);
        Path outputDir = tempDir.resolve("output-" + chartName);
        Files.createDirectories(inputDir);
        Files.createDirectories(outputDir);

        listener.writeHelmFiles(
                chartName,
                buildProject(inputDir),
                new TestHelmChartConfig(chartName, inputDir).withCrds(CrdsMode.TEMPLATES, true),
                Collections.emptyList(),
                inputDir,
                outputDir,
                buildGeneratedFiles(),
                Collections.emptyMap(),
                Collections.emptyMap(),
                Collections.emptyList());

        Path chartDir = outputDir.resolve(chartName);
        assertFalse(Files.exists(chartDir.resolve("files")), "The files directory should not exist");
        assertFalse(Files.exists(chartDir.resolve("templates").resolve("crds.yaml")),
                "The CRDs template should not be generated");
        assertFalse(Files.readString(chartDir.resolve("values.yaml")).contains("crds"),
                "The crds.install value should not be generated");
    }

    @Test
    public void shouldIncludeCRDsAsTemplatesInTarball() throws IOException {
        String chartName = "crds-tarball";
        Path chartDir = writeChartWithCRDs(chartName, new TestHelmChartConfig(chartName, tempDir) {
            @Override
            public boolean createTarFile() {
                return true;
            }
        }.withCrds(CrdsMode.TEMPLATES, true));

        Set<String> entries = new HashSet<>();
        try (TarArchiveInputStream tar = new TarArchiveInputStream(new GzipCompressorInputStream(
                Files.newInputStream(chartDir.getParent().resolve(chartName + "-1.0.0.tar.gz"))))) {
            for (TarArchiveEntry entry = tar.getNextEntry(); entry != null; entry = tar.getNextEntry()) {
                entries.add(entry.getName());
            }
        }

        assertTrue(entries.contains(chartName + "/templates/crds.yaml"), "Missing CRDs template. Actual entries: " + entries);
        assertTrue(entries.contains(chartName + "/files/crds/generated.example.com-v1.yml"),
                "Missing generated CRD. Actual entries: " + entries);
        assertTrue(entries.contains(chartName + "/files/crds/user.example.com.yaml"),
                "Missing user CRD. Actual entries: " + entries);
    }

    @Test
    public void shouldNotOverwriteExistingCRDsTemplate() throws IOException {
        String customTemplate = "# custom CRDs template\n";
        Path chartDir = writeChartWithCRDs("crds-custom-template",
                new TestHelmChartConfig("crds-custom-template", tempDir).withCrds(CrdsMode.TEMPLATES, true),
                Map.of("crds.yaml", customTemplate.getBytes()));

        assertEquals(customTemplate, Files.readString(chartDir.resolve("templates").resolve("crds.yaml")),
                "The existing CRDs template should not be overwritten");
        assertTrue(Files.exists(chartDir.resolve("files").resolve("crds").resolve("generated.example.com-v1.yml")),
                "The CRDs should still be available in the files directory");
    }

    private Path writeChartWithCRDs(String chartName, HelmChartConfig helmConfig) throws IOException {
        return writeChartWithCRDs(chartName, helmConfig, Collections.emptyMap());
    }

    private Path writeChartWithCRDs(String chartName, HelmChartConfig helmConfig, Map<String, byte[]> additionalTemplates)
            throws IOException {
        QuarkusHelmWriterSessionListener listener = new QuarkusHelmWriterSessionListener();

        Path inputDir = tempDir.resolve("input-" + chartName);
        Path outputDir = tempDir.resolve("output-" + chartName);
        Files.createDirectories(inputDir.resolve("crds"));
        Files.createDirectories(outputDir);
        Files.writeString(inputDir.resolve("crds").resolve("user.example.com.yaml"), buildCRD("user", "User CRD"));

        Map<String, byte[]> additionalCRDs = new LinkedHashMap<>();
        additionalCRDs.put("generated.example.com-v1.yml", buildCRD("generated", "Use {{ not a template }}").getBytes());

        listener.writeHelmFiles(
                chartName,
                buildProject(inputDir),
                helmConfig,
                Collections.emptyList(),
                inputDir,
                outputDir,
                buildGeneratedFiles(),
                additionalTemplates,
                additionalCRDs,
                Collections.emptyList());

        return outputDir.resolve(chartName);
    }

    private static String buildCRD(String plural, String description) {
        return "apiVersion: apiextensions.k8s.io/v1\n" +
                "kind: CustomResourceDefinition\n" +
                "metadata:\n" +
                "  name: " + plural + ".example.com\n" +
                "spec:\n" +
                "  group: example.com\n" +
                "  names:\n" +
                "    kind: " + plural + "\n" +
                "    plural: " + plural + "\n" +
                "  scope: Namespaced\n" +
                "  versions:\n" +
                "    - name: v1\n" +
                "      served: true\n" +
                "      storage: true\n" +
                "      schema:\n" +
                "        openAPIV3Schema:\n" +
                "          description: \"" + description + "\"\n" +
                "          type: object\n";
    }

    private static ValueReferenceConfig valueReference(String value, String profile, Map<String, String> valueAsMap) {
        return new ValueReferenceConfig() {
            @Override
            public Optional<String> property() {
                return Optional.empty();
            }

            @Override
            public Optional<java.util.List<String>> paths() {
                return Optional.empty();
            }

            @Override
            public Optional<Boolean> createIfMissing() {
                return Optional.empty();
            }

            @Override
            public Optional<String> profile() {
                return Optional.ofNullable(profile);
            }

            @Override
            public Optional<String> value() {
                return Optional.ofNullable(value);
            }

            @Override
            public Optional<Integer> valueAsInt() {
                return Optional.empty();
            }

            @Override
            public Optional<Boolean> valueAsBool() {
                return Optional.empty();
            }

            @Override
            public Map<String, String> valueAsMap() {
                return valueAsMap;
            }

            @Override
            public Optional<java.util.List<String>> valueAsList() {
                return Optional.empty();
            }

            @Override
            public Optional<String> expression() {
                return Optional.empty();
            }

            @Override
            public Optional<String> description() {
                return Optional.empty();
            }

            @Override
            public Optional<Integer> minimum() {
                return Optional.empty();
            }

            @Override
            public Optional<Integer> maximum() {
                return Optional.empty();
            }

            @Override
            public Optional<String> pattern() {
                return Optional.empty();
            }

            @Override
            public boolean required() {
                return false;
            }
        };
    }

    private Map<String, byte[]> buildGeneratedFiles() {
        Map<String, byte[]> files = new LinkedHashMap<>();
        String deploymentYaml = "apiVersion: apps/v1\n" +
                "kind: Deployment\n" +
                "metadata:\n" +
                "  name: test-app\n" +
                "spec:\n" +
                "  replicas: 1\n" +
                "  selector:\n" +
                "    matchLabels:\n" +
                "      app: test-app\n" +
                "  template:\n" +
                "    metadata:\n" +
                "      labels:\n" +
                "        app: test-app\n" +
                "    spec:\n" +
                "      containers:\n" +
                "        - name: test-app\n" +
                "          image: test-app:latest\n" +
                "          ports:\n" +
                "            - containerPort: 8080\n";
        files.put("kubernetes.yml", deploymentYaml.getBytes());
        return files;
    }

    private Map<String, byte[]> buildAdditionalTemplates() {
        Map<String, byte[]> templates = new LinkedHashMap<>();
        String yaml = "apiVersion: rbac.authorization.k8s.io/v1\n" +
                "kind: ClusterRoleBinding\n" +
                "metadata:\n" +
                "  name: my-cluster-role-binding\n" +
                "subjects:\n" +
                "  - kind: ServiceAccount\n" +
                "    name: my-service-account\n" +
                "roleRef:\n" +
                "  kind: ClusterRole\n" +
                "  name: my-cluster-role\n" +
                "  apiGroup: rbac.authorization.k8s.io\n";
        templates.put("clusterrolebinding.yaml", yaml.getBytes());
        return templates;
    }

    private static ExpressionConfig expression(String path, String expression) {
        return expression(path, null, expression);
    }

    private static ExpressionConfig expression(String path, List<String> paths, String expression) {
        return new ExpressionConfig() {
            @Override
            public Optional<String> path() {
                return Optional.ofNullable(path);
            }

            @Override
            public Optional<List<String>> paths() {
                return Optional.ofNullable(paths);
            }

            @Override
            public String expression() {
                return expression;
            }

            @Override
            public Optional<Boolean> createIfMissing() {
                return Optional.empty();
            }
        };
    }

    private static class TestHelmChartConfig implements HelmChartConfig {
        private final String chartName;
        private final Path inputDir;
        private final boolean useHelmExpressions;
        private final Map<String, ExpressionConfig> customExpressions;
        private CrdsMode crdsMode = CrdsMode.CRDS_DIRECTORY;
        private boolean crdsKeep = true;
        private String crdsProperty = "crds.install";

        TestHelmChartConfig withCrds(CrdsMode mode, boolean keep) {
            this.crdsMode = mode;
            this.crdsKeep = keep;
            return this;
        }

        TestHelmChartConfig withCrdsProperty(String property) {
            this.crdsProperty = property;
            return this;
        }

        TestHelmChartConfig(String chartName, Path inputDir) {
            this(chartName, inputDir, false);
        }

        TestHelmChartConfig(String chartName, Path inputDir, boolean useHelmExpressions) {
            this(chartName, inputDir, useHelmExpressions, null);
        }

        TestHelmChartConfig(String chartName, Path inputDir, Map<String, ExpressionConfig> customExpressions) {
            this(chartName, inputDir, false, customExpressions);
        }

        private TestHelmChartConfig(String chartName, Path inputDir, boolean useHelmExpressions,
                Map<String, ExpressionConfig> customExpressions) {
            this.chartName = chartName;
            this.inputDir = inputDir;
            this.useHelmExpressions = useHelmExpressions;
            this.customExpressions = customExpressions;
        }

        @Override
        public boolean enabled() {
            return true;
        }

        @Override
        public Optional<String> name() {
            return Optional.of(chartName);
        }

        @Override
        public Optional<String> home() {
            return Optional.empty();
        }

        @Override
        public Optional<java.util.List<String>> sources() {
            return Optional.empty();
        }

        @Override
        public Optional<String> version() {
            return Optional.empty();
        }

        @Override
        public Optional<String> description() {
            return Optional.empty();
        }

        @Override
        public Optional<java.util.List<String>> keywords() {
            return Optional.empty();
        }

        @Override
        public Map<String, MaintainerConfig> maintainers() {
            return Collections.emptyMap();
        }

        @Override
        public Optional<String> icon() {
            return Optional.empty();
        }

        @Override
        public String apiVersion() {
            return "v2";
        }

        @Override
        public Optional<String> condition() {
            return Optional.empty();
        }

        @Override
        public Optional<String> tags() {
            return Optional.empty();
        }

        @Override
        public Optional<String> appVersion() {
            return Optional.empty();
        }

        @Override
        public Optional<Boolean> deprecated() {
            return Optional.empty();
        }

        @Override
        public Map<String, String> annotations() {
            return Collections.emptyMap();
        }

        @Override
        public Optional<String> kubeVersion() {
            return Optional.empty();
        }

        @Override
        public Map<String, HelmDependencyConfig> dependencies() {
            return Collections.emptyMap();
        }

        @Override
        public Optional<String> type() {
            return Optional.empty();
        }

        @Override
        public String valuesRootAlias() {
            return "app";
        }

        @Override
        public String notes() {
            return "";
        }

        @Override
        public String extension() {
            return "tar.gz";
        }

        @Override
        public Optional<String> tarFileClassifier() {
            return Optional.empty();
        }

        @Override
        public boolean createTarFile() {
            return false;
        }

        @Override
        public boolean createValuesSchemaFile() {
            return false;
        }

        @Override
        public boolean createReadmeFile() {
            return false;
        }

        @Override
        public Map<String, ValueReferenceConfig> values() {
            return Collections.emptyMap();
        }

        @Override
        public Map<String, ExpressionConfig> expressions() {
            if (customExpressions != null) {
                return customExpressions;
            }
            Map<String, ExpressionConfig> exprs = new LinkedHashMap<>();
            if (useHelmExpressions) {
                // Expression para template Helm (com {{ }})
                exprs.put("0", new ExpressionConfig() {
                    @Override
                    public Optional<String> path() {
                        return Optional.of("(kind == ClusterRoleBinding).roleRef.name");
                    }

                    @Override
                    public Optional<List<String>> paths() {
                        return Optional.empty();
                    }

                    @Override
                    public String expression() {
                        return "{{ .Release.Namespace }}-my-custom-cluster-role";
                    }

                    @Override
                    public Optional<Boolean> createIfMissing() {
                        return Optional.empty();
                    }
                });
            } else {
                // Expression original para YAML puro
                exprs.put("0", new ExpressionConfig() {
                    @Override
                    public Optional<String> path() {
                        return Optional.of(
                                "(kind == ClusterRoleBinding && metadata.name == my-cluster-role-binding).roleRef.name");
                    }

                    @Override
                    public Optional<List<String>> paths() {
                        return Optional.empty();
                    }

                    @Override
                    public String expression() {
                        return "{{ .Release.Namespace }}-my-cluster-role";
                    }

                    @Override
                    public Optional<Boolean> createIfMissing() {
                        return Optional.empty();
                    }
                });
            }
            return exprs;
        }

        @Override
        public Map<String, AddIfStatementConfig> addIfStatement() {
            return Collections.emptyMap();
        }

        @Override
        public String inputDirectory() {
            return inputDir.toString();
        }

        @Override
        public String outputDirectory() {
            return "helm";
        }

        @Override
        public HelmRepository repository() {
            return new HelmRepository() {
                @Override
                public boolean push() {
                    return false;
                }

                @Override
                public Optional<String> deploymentTarget() {
                    return Optional.empty();
                }

                @Override
                public Optional<HelmRepositoryType> type() {
                    return Optional.empty();
                }

                @Override
                public Optional<String> url() {
                    return Optional.empty();
                }

                @Override
                public Optional<String> username() {
                    return Optional.empty();
                }

                @Override
                public Optional<String> password() {
                    return Optional.empty();
                }

                @Override
                public boolean insecure() {
                    return false;
                }
            };
        }

        @Override
        public boolean mapSystemProperties() {
            return true;
        }

        @Override
        public boolean disableNamingValidation() {
            return true;
        }

        @Override
        public String valuesProfileSeparator() {
            return ".";
        }

        @Override
        public ValuesSchemaConfig valuesSchema() {
            return new ValuesSchemaConfig() {
                @Override
                public String title() {
                    return "Values";
                }

                @Override
                public Map<String, ValuesSchemaPropertyConfig> properties() {
                    return Collections.emptyMap();
                }
            };
        }

        @Override
        public InitTaskHookConfig initTaskHook() {
            return new InitTaskHookConfig() {
                @Override
                public boolean enabled() {
                    return false;
                }

                @Override
                public String hooks() {
                    return "post-install,post-upgrade";
                }

                @Override
                public String deletePolicy() {
                    return "before-hook-creation";
                }
            };
        }

        @Override
        public CrdsConfig crds() {
            return new CrdsConfig() {
                @Override
                public CrdsMode mode() {
                    return crdsMode;
                }

                @Override
                public String property() {
                    return crdsProperty;
                }

                @Override
                public boolean keep() {
                    return crdsKeep;
                }
            };
        }
    }
}
