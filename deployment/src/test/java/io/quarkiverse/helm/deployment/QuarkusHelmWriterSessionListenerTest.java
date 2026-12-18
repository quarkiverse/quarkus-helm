package io.quarkiverse.helm.deployment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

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

    // see: https://github.com/quarkiverse/quarkus-helm/issues/433
    @Test
    public void shouldKeepQuotesOfValuesEndingWithCurlyBrackets() throws IOException {
        String backendConfig = "{\"port\":{\"someport\":\"mybackendconfig\"}}";
        String service = writeService("test-chart-curly-brackets",
                "    cloud.google.com/backend-config: '" + backendConfig + "'\n"
                        + "    short: '{\"a\":{\"b\":1}}'\n");

        Map<String, Object> resource = Serialization.yamlMapper().readValue(service, Map.class);
        Map<String, Object> annotations = (Map<String, Object>) ((Map<String, Object>) resource.get("metadata"))
                .get("annotations");
        assertEquals(backendConfig, annotations.get("cloud.google.com/backend-config"),
                "The annotation should not be modified. Actual content:\n" + service);
        assertEquals("{\"a\":{\"b\":1}}", annotations.get("short"),
                "The annotation should not be modified. Actual content:\n" + service);
    }

    // see: https://github.com/quarkiverse/quarkus-helm/issues/433
    @Test
    public void shouldOnlyRemoveQuotesOfValuesThatAreHelmExpressions() throws IOException {
        String service = writeService("test-chart-expression-quotes",
                "    expression: '{{ .Values.app.foo }}'\n"
                        + "    prefixed: 'prefix-{{ .Values.app.foo }}'\n"
                        + "    suffixed: '{{ .Values.app.foo }}-suffix'\n");

        assertTrue(service.contains("expression: {{ .Values.app.foo }}" + System.lineSeparator()),
                "The quotes of a Helm expression should be removed. Actual content:\n" + service);
        assertTrue(service.contains("prefixed: \"prefix-{{ .Values.app.foo }}\"" + System.lineSeparator()),
                "The value with a prefix should keep both quotes. Actual content:\n" + service);
        assertTrue(service.contains("suffixed: \"{{ .Values.app.foo }}-suffix\"" + System.lineSeparator()),
                "The value with a suffix should keep both quotes. Actual content:\n" + service);
    }

    private String writeService(String chartName, String annotations) throws IOException {
        QuarkusHelmWriterSessionListener listener = new QuarkusHelmWriterSessionListener();

        Path inputDir = tempDir.resolve("input-" + chartName);
        Path outputDir = tempDir.resolve("output-" + chartName);
        Files.createDirectories(inputDir);
        Files.createDirectories(outputDir);

        String serviceYaml = "apiVersion: v1\n" +
                "kind: Service\n" +
                "metadata:\n" +
                "  annotations:\n" +
                annotations +
                "  name: test-app\n";
        Map<String, byte[]> generatedFiles = new LinkedHashMap<>();
        generatedFiles.put("kubernetes.yml", serviceYaml.getBytes());

        listener.writeHelmFiles(
                chartName,
                buildProject(inputDir),
                new TestHelmChartConfig(chartName, inputDir),
                Collections.emptyList(),
                inputDir,
                outputDir,
                generatedFiles,
                Collections.emptyMap(),
                Collections.emptyMap(),
                Collections.emptyList());

        return Files.readString(outputDir.resolve(chartName).resolve("templates").resolve("service.yaml"));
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
    }
}
