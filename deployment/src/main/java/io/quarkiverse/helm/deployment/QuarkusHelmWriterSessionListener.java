package io.quarkiverse.helm.deployment;

import static io.quarkiverse.helm.deployment.utils.HelmConfigUtils.deductProperty;
import static io.quarkiverse.helm.deployment.utils.HelmTarArchiver.createTarBall;
import static io.quarkiverse.helm.deployment.utils.MapUtils.toMultiValueUnsortedMap;
import static io.quarkiverse.helm.deployment.utils.MapUtils.toPlainMap;
import static io.quarkiverse.helm.deployment.utils.ValuesSchemaUtils.createSchema;
import static io.quarkiverse.helm.deployment.utils.YamlExpressionParserUtils.EMPTY;
import static io.quarkiverse.helm.deployment.utils.YamlExpressionParserUtils.END_EXPRESSION_TOKEN;
import static io.quarkiverse.helm.deployment.utils.YamlExpressionParserUtils.END_TAG;
import static io.quarkiverse.helm.deployment.utils.YamlExpressionParserUtils.QUOTE_CONVERSION;
import static io.quarkiverse.helm.deployment.utils.YamlExpressionParserUtils.SEPARATOR_QUOTES;
import static io.quarkiverse.helm.deployment.utils.YamlExpressionParserUtils.SEPARATOR_TOKEN;
import static io.quarkiverse.helm.deployment.utils.YamlExpressionParserUtils.START_EXPRESSION_TOKEN;
import static io.quarkiverse.helm.deployment.utils.YamlExpressionParserUtils.START_TAG;
import static io.quarkiverse.helm.deployment.utils.YamlExpressionParserUtils.createPathIfMissing;
import static io.quarkiverse.helm.deployment.utils.YamlExpressionParserUtils.read;
import static io.quarkiverse.helm.deployment.utils.YamlExpressionParserUtils.readAndSet;
import static io.quarkiverse.helm.deployment.utils.YamlExpressionParserUtils.set;
import static io.quarkiverse.helm.deployment.utils.YamlExpressionParserUtils.shouldCreatePathIfMissing;
import static io.quarkiverse.helm.deployment.utils.YamlExpressionParserUtils.toExpression;
import static org.apache.commons.lang3.ObjectUtils.isEmpty;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.apache.commons.lang3.StringUtils;
import org.jboss.logging.Logger;

import io.dekorate.ConfigReference;
import io.dekorate.project.Project;
import io.dekorate.utils.Exec;
import io.dekorate.utils.Maps;
import io.dekorate.utils.Serialization;
import io.github.yamlpath.YamlExpressionParser;
import io.github.yamlpath.YamlPath;
import io.quarkiverse.helm.deployment.utils.FileUtils;
import io.quarkiverse.helm.deployment.utils.MapUtils;
import io.quarkiverse.helm.deployment.utils.ReadmeBuilder;
import io.quarkiverse.helm.deployment.utils.ValuesHolder;
import io.quarkiverse.helm.model.Chart;
import io.quarkiverse.helm.model.HelmDependency;
import io.quarkiverse.helm.model.Maintainer;
import io.quarkiverse.helm.spi.AdditionalHelmTemplateBuildItem;
import tools.jackson.core.type.TypeReference;

public class QuarkusHelmWriterSessionListener {
    private static final String YAML = ".yaml";
    private static final String YAML_REG_EXP = ".*?\\.ya?ml$";
    private static final String CHART_FILENAME = "Chart" + YAML;
    private static final String VALUES = "values";
    private static final String TEMPLATES = "templates";
    private static final String CHARTS = "charts";
    private static final String NOTES = "NOTES.txt";
    private static final String VALUES_SCHEMA = "values.schema.json";
    private static final String README = "README.md";
    private static final List<String> ADDITIONAL_CHART_FILES = Arrays.asList("LICENSE", "app-readme.md",
            "questions.yml", "questions.yaml", "requirements.yml", "requirements.yaml", "crds");
    private static final String KIND = "kind";
    private static final String METADATA = "metadata";
    private static final String NAME = "name";
    private static final String ENVIRONMENT_PROPERTY_GROUP = "envs.";
    private static final String IF_STATEMENT_START_TAG = "{{- if .Values.%s }}";
    private static final String IF_STATEMENT_ENABLED_BY_DEFAULT_START_TAG = "{{- if dig %s true .Values.AsMap }}";
    private static final String TEMPLATE_FUNCTION_START_TAG = "{{- define";
    private static final String TEMPLATE_FUNCTION_END_TAG = "{{- end }}";
    private static final String HELM_HELPER_PREFIX = "_";
    private static final String CRDS = "crds";
    private static final String FILES = "files";
    private static final String CRDS_TEMPLATE = CRDS + YAML;
    private static final String CRDS_INSTALL_DESCRIPTION = "Determine if the Custom Resource Definitions (CRDs) should be installed or not.";
    private static final boolean APPEND = true;
    private static final Logger LOGGER = Logger.getLogger(QuarkusHelmWriterSessionListener.class);

    /**
     * Needs to be public in order to be called from outside the session context.
     *
     * @return the list of the Helm generated files.
     */
    public Map<String, String> writeHelmFiles(String name,
            Project project,
            HelmChartConfig helmConfig,
            List<ConfigReference> valueReferencesFromDecorators,
            Path inputDir,
            Path outputDir,
            Map<String, byte[]> generatedFiles,
            Map<String, byte[]> additionalTemplates,
            Map<String, byte[]> additionalCRDs,
            List<AdditionalHelmTemplateBuildItem.ReplacedResource> replacedResources) {
        Map<String, String> artifacts = new HashMap<>();
        if (helmConfig.enabled()) {

            try {
                LOGGER.info(String.format("Creating Helm Chart \"%s\"", name));
                validateExpressions(helmConfig);
                boolean crdsAsTemplates = helmConfig.crds().mode() == CrdsMode.TEMPLATES
                        && hasCRDs(inputDir, additionalCRDs);
                ValuesHolder values = populateValuesFromConfig(helmConfig, inputDir, crdsAsTemplates);
                List<Map<Object, Object>> resources = populateValuesFromConfigReferences(helmConfig, generatedFiles, values,
                        valueReferencesFromDecorators);
                artifacts.putAll(processTemplates(name, helmConfig, inputDir, outputDir, resources, additionalTemplates,
                        replacedResources));
                artifacts.putAll(createChartYaml(name, helmConfig, project, inputDir, outputDir));
                artifacts.putAll(createValuesYaml(name, helmConfig, inputDir, outputDir, values));

                // To follow Helm file structure standards:
                artifacts.putAll(createEmptyChartFolder(name, outputDir));
                artifacts.putAll(addNotesIntoTemplatesFolder(name, helmConfig, inputDir, outputDir));
                artifacts.putAll(addAdditionalResources(name, inputDir, outputDir, crdsAsTemplates));
                artifacts.putAll(addAdditionalCRDs(name, outputDir, additionalCRDs, crdsAsTemplates));
                if (crdsAsTemplates) {
                    artifacts.putAll(addCRDsTemplate(name, helmConfig, outputDir));
                }

                // Final step: packaging
                if (helmConfig.createTarFile() || helmConfig.repository().push()) {
                    fetchDependencies(name, helmConfig, outputDir);
                    artifacts.putAll(createTarball(name, helmConfig, project, outputDir, artifacts));
                }

            } catch (IOException e) {
                throw new RuntimeException("Error writing resources", e);
            }
        }

        return artifacts;
    }

    private Map<String, String> addAdditionalResources(String name, Path inputDir, Path outputDir, boolean crdsAsTemplates)
            throws IOException {
        if (inputDir == null || !inputDir.toFile().exists()) {
            return Collections.emptyMap();
        }

        Map<String, String> artifacts = new HashMap<>();
        for (File source : inputDir.toFile().listFiles()) {
            if (crdsAsTemplates && isCRDsDirectory(source)) {
                // the CRDs are rendered by the CRDs template, so they must not be in the "crds" directory
                Path crdDir = getCRDsOutputDir(name, outputDir, crdsAsTemplates);
                Files.createDirectories(crdDir);
                for (File file : source.listFiles(File::isFile)) {
                    Path destination = crdDir.resolve(file.getName());
                    Files.copy(file.toPath(), destination);
                    artifacts.put(destination.toString(), EMPTY);
                }
            } else if (ADDITIONAL_CHART_FILES.stream().anyMatch(source.getName()::equalsIgnoreCase)) {
                artifacts.putAll(addAdditionalResource(name, outputDir, source));
            }
        }

        return artifacts;
    }

    private Map<String, String> addAdditionalCRDs(String name, Path outputDir, Map<String, byte[]> additionalCRDs,
            boolean crdsAsTemplates) throws IOException {
        if (additionalCRDs == null || additionalCRDs.isEmpty()) {
            return Collections.emptyMap();
        }

        Path crdDir = getCRDsOutputDir(name, outputDir, crdsAsTemplates);
        Files.createDirectories(crdDir);

        Map<String, String> artifacts = new HashMap<>();
        for (Map.Entry<String, byte[]> entry : additionalCRDs.entrySet()) {
            Path destination = crdDir.resolve(entry.getKey());
            writeFile(new String(entry.getValue()), destination);
            artifacts.put(destination.toString(), EMPTY);
        }

        return artifacts;
    }

    /**
     * Generates the template that renders the CRDs of the "files/crds" directory as regular resources. Since the CRDs are
     * loaded using ".Files.Get", their content is not interpreted by the Helm template engine.
     */
    private Map<String, String> addCRDsTemplate(String name, HelmChartConfig helmConfig, Path outputDir) throws IOException {
        Path template = getChartOutputDir(name, outputDir).resolve(TEMPLATES).resolve(CRDS_TEMPLATE);
        if (Files.exists(template)) {
            LOGGER.warnf("The template '%s' already exists, so the template that installs the CRDs won't be generated. "
                    + "The CRDs are available in the '%s/%s' directory of the chart.", CRDS_TEMPLATE, FILES, CRDS);
            return Collections.emptyMap();
        }

        List<String> lines = new ArrayList<>();
        lines.add(ifStatementEnabledByDefault(deductProperty(helmConfig, helmConfig.crds().property())));
        lines.add("{{- range $path, $_ := .Files.Glob \"" + FILES + "/" + CRDS + "/*.{yml,yaml}\" }}");
        lines.add("{{- range $document := regexSplit \"(?m)^---\\\\s*$\" ($.Files.Get $path) -1 }}");
        lines.add("{{- $crd := fromYaml $document }}");
        lines.add("{{- if $crd }}");
        if (helmConfig.crds().keep()) {
            lines.add("{{- $annotations := merge (dict \"helm.sh/resource-policy\" \"keep\") "
                    + "(default dict $crd.metadata.annotations) }}");
            lines.add("{{- $_ := set $crd.metadata \"annotations\" $annotations }}");
        }
        lines.add("---");
        lines.add("{{ toYaml $crd }}");
        lines.add("{{- end }}");
        lines.add("{{- end }}");
        lines.add("{{- end }}");
        lines.add("{{- end }}");

        return writeFile(String.join(System.lineSeparator(), lines) + System.lineSeparator(), template);
    }

    /**
     * Generates an if statement that is also true when the property is not set, for example when the user removes it
     * using "--set property=null". The "dig" function needs a plain map, and ".Values" is not, so it uses ".Values.AsMap".
     */
    private static String ifStatementEnabledByDefault(String property) {
        String keys = Arrays.stream(property.split(Pattern.quote(".")))
                .map(key -> "\"" + key + "\"")
                .collect(Collectors.joining(" "));
        return String.format(IF_STATEMENT_ENABLED_BY_DEFAULT_START_TAG, keys);
    }

    private Path getCRDsOutputDir(String name, Path outputDir, boolean crdsAsTemplates) {
        Path chartDir = getChartOutputDir(name, outputDir);
        return crdsAsTemplates ? chartDir.resolve(FILES).resolve(CRDS) : chartDir.resolve(CRDS);
    }

    private boolean hasCRDs(Path inputDir, Map<String, byte[]> additionalCRDs) {
        if (additionalCRDs != null && !additionalCRDs.isEmpty()) {
            return true;
        }

        if (inputDir == null || !inputDir.toFile().exists()) {
            return false;
        }

        for (File source : inputDir.toFile().listFiles()) {
            if (isCRDsDirectory(source) && source.listFiles(File::isFile).length > 0) {
                return true;
            }
        }

        return false;
    }

    private boolean isCRDsDirectory(File source) {
        return source.isDirectory() && CRDS.equalsIgnoreCase(source.getName());
    }

    private Map<String, String> addAdditionalResource(String name, Path outputDir, File source)
            throws IOException {
        if (!source.exists()) {
            return Collections.emptyMap();
        }

        Path destination = getChartOutputDir(name, outputDir).resolve(source.getName());
        if (source.isDirectory()) {
            Files.createDirectory(destination);
            for (File file : source.listFiles()) {
                Files.copy(new FileInputStream(file), destination.resolve(file.getName()));
            }
        } else {
            Files.copy(new FileInputStream(source), destination);
        }

        return Collections.singletonMap(destination.toString(), EMPTY);
    }

    private void fetchDependencies(String name, HelmChartConfig helmConfig, Path outputDir) {
        if (helmConfig.dependencies() != null && !helmConfig.dependencies().isEmpty()) {
            Path chartFolder = getChartOutputDir(name, outputDir);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            boolean success = Exec.inPath(chartFolder)
                    .redirectingOutput(out)
                    .commands("helm", "dependency", "build");

            if (success) {
                LOGGER.info("Dependencies successfully fetched");
            } else {
                throw new RuntimeException("Error fetching Helm dependencies. Cause: " + new String(out.toByteArray()));
            }
        }
    }

    private Map<String, String> addNotesIntoTemplatesFolder(String name, HelmChartConfig helmConfig, Path inputDir,
            Path outputDir)
            throws IOException {
        InputStream notesInputStream;

        File notesInInputDir = inputDir.resolve(NOTES).toFile();
        if (notesInInputDir.exists()) {
            notesInputStream = new FileInputStream(notesInInputDir);
        } else {
            if (isEmpty(helmConfig.notes())) {
                return Collections.emptyMap();
            }

            notesInputStream = getResourceFromClasspath(helmConfig.notes());
        }

        if (notesInputStream == null) {
            throw new RuntimeException("Could not find the notes template file in the classpath at " + helmConfig.notes());
        }
        Path chartOutputDir = getChartOutputDir(name, outputDir).resolve(TEMPLATES).resolve(NOTES);
        Files.copy(notesInputStream, chartOutputDir);
        return Collections.singletonMap(chartOutputDir.toString(), EMPTY);
    }

    private InputStream getResourceFromClasspath(String notes) {
        // Try to locate the file from the context class loader
        return Thread.currentThread().getContextClassLoader().getResourceAsStream(notes);
    }

    private Map<String, String> createEmptyChartFolder(String name, Path outputDir)
            throws IOException {
        Path emptyChartsDir = getChartOutputDir(name, outputDir).resolve(CHARTS);
        Files.createDirectories(emptyChartsDir);
        return Collections.singletonMap(emptyChartsDir.toString(), EMPTY);
    }

    private Map<String, String> createValuesYaml(String name, HelmChartConfig helmConfig,
            Path inputDir, Path outputDir, ValuesHolder valuesHolder)
            throws IOException {
        Map<String, ValuesHolder.HelmValueHolder> prodValues = valuesHolder.getProdValues();
        Map<String, Map<String, ValuesHolder.HelmValueHolder>> valuesByProfile = valuesHolder.getValuesByProfile();

        Map<String, String> artifacts = new HashMap<>();

        // first, we process the values in each profile
        for (Map.Entry<String, Map<String, ValuesHolder.HelmValueHolder>> valuesInProfile : valuesByProfile.entrySet()) {
            String profile = valuesInProfile.getKey();
            Map<String, ValuesHolder.HelmValueHolder> values = valuesInProfile.getValue();
            // Populate the profiled values with the one from prod if the key does not exist
            for (Map.Entry<String, ValuesHolder.HelmValueHolder> prodValue : prodValues.entrySet()) {
                if (!values.containsKey(prodValue.getKey())) {
                    values.put(prodValue.getKey(), prodValue.getValue());
                }
            }

            // Create the values.<profile>.yaml file
            artifacts.putAll(writeFileAsYaml(
                    mergeWithFileIfExists(inputDir, VALUES + helmConfig.valuesProfileSeparator() + profile + YAML,
                            toValuesMap(values)),
                    getChartOutputDir(name, outputDir)
                            .resolve(VALUES + helmConfig.valuesProfileSeparator() + profile + YAML)));
        }

        // Next, we process the prod profile
        artifacts.putAll(writeFileAsYaml(toValuesMap(prodValues),
                getChartOutputDir(name, outputDir).resolve(VALUES + YAML)));

        // Next, the "values.schema.json" file
        if (helmConfig.createValuesSchemaFile()) {
            Map<String, Object> schemaAsMap = createSchema(helmConfig, prodValues);
            artifacts.putAll(
                    writeFileAsJson(mergeWithFileIfExists(inputDir, VALUES_SCHEMA, MapUtils.toMultiValueSortedMap(schemaAsMap)),
                            getChartOutputDir(name, outputDir).resolve(VALUES_SCHEMA)));
        } else {
            artifacts.putAll(addAdditionalResource(name, outputDir, inputDir.resolve(VALUES_SCHEMA).toFile()));
        }

        // Next, the "README.md" file
        if (helmConfig.createReadmeFile()) {
            String readmeContent = ReadmeBuilder.build(name, helmConfig, prodValues);
            artifacts.putAll(writeFile(readmeContent, getChartOutputDir(name, outputDir).resolve(README)));
        } else {
            artifacts.putAll(addAdditionalResource(name, outputDir, inputDir.resolve(README).toFile()));
        }

        return artifacts;
    }

    private Map<String, Object> toValuesMap(Map<String, ValuesHolder.HelmValueHolder> holder) {
        Map<String, Object> values = new HashMap<>();
        for (Map.Entry<String, ValuesHolder.HelmValueHolder> value : holder.entrySet()) {
            // Deep clone the value: map values are shared between the prod and profile-specific holders, and
            // merging a custom values.<profile>.yaml file mutates the nested maps in place, which would leak
            // profile-specific values into the values.yaml file (and into the other profiles).
            values.put(value.getKey(), MapUtils.deepClone(value.getValue().value));
        }

        return MapUtils.toMultiValueSortedMap(values);
    }

    private Map<String, Object> mergeWithFileIfExists(Path inputDir, String file, Map<String, Object> valuesAsMultiValueMap) {
        File templateValuesFile = inputDir.resolve(file).toFile();
        if (templateValuesFile.exists()) {
            Map<String, Object> result = new HashMap<>();
            Map<String, Object> yaml = Serialization.unmarshal(templateValuesFile,
                    new TypeReference<Map<String, Object>>() {
                    });
            result.putAll(yaml);
            // first, incorporate the properties from the file
            Maps.merge(valuesAsMultiValueMap, result);
            // then, merge it with the generated data
            Maps.merge(result, valuesAsMultiValueMap);
            return result;
        }

        return valuesAsMultiValueMap;
    }

    private Map<String, String> createTarball(String name, HelmChartConfig helmConfig, Project project,
            Path outputDir,
            Map<String, String> artifacts) throws IOException {

        File tarballFile = outputDir.resolve(String.format("%s-%s%s.%s",
                name,
                getVersion(helmConfig, project),
                helmConfig.tarFileClassifier().map(c -> "-" + c).orElse(EMPTY),
                helmConfig.extension()))
                .toFile();

        LOGGER.debug(String.format("Creating Helm configuration Tarball: '%s'", tarballFile));

        Path helmSources = getChartOutputDir(name, outputDir);

        List<File> files = new ArrayList<>();
        for (String filePath : artifacts.keySet()) {
            File file = new File(filePath);
            if (file.isDirectory()) {
                files.addAll(Arrays.asList(file.listFiles()));
            } else {
                files.add(file);
            }
        }

        createTarBall(tarballFile, helmSources.toFile(), files, helmConfig.extension(),
                tae -> tae.setName(String.format("%s/%s", name, tae.getName())));

        return Collections.singletonMap(tarballFile.toString(), null);
    }

    private String getVersion(HelmChartConfig helmConfig, Project project) {
        return helmConfig.version().orElse(project.getBuildInfo().getVersion());
    }

    private Map<String, String> processTemplates(String name, HelmChartConfig helmConfig,
            Path inputDir,
            Path outputDir,
            List<Map<Object, Object>> resources,
            Map<String, byte[]> additionalTemplates,
            List<AdditionalHelmTemplateBuildItem.ReplacedResource> replacedResources) throws IOException {

        Map<String, String> templates = new HashMap<>();
        Path templatesDir = getChartOutputDir(name, outputDir).resolve(TEMPLATES);
        Files.createDirectories(templatesDir);

        Map<String, String> functionsByResource = processUserDefinedTemplates(inputDir, templates, templatesDir);
        Set<String> unusedUserTemplates = new HashSet<>(functionsByResource.keySet());
        // Split yamls in separated files by kind
        for (Map<Object, Object> resource : resources) {
            String kind = (String) resource.get(KIND);

            if (isReplaced(kind, getNameFromResource(resource), replacedResources)) {
                continue;
            }

            // Add user defined expressions
            applyExpressionsToResource(resource, helmConfig.expressions());

            ensureServiceAccountSubjectNamespaceIsPopulated(resource);

            Path targetFile = templatesDir.resolve(kind.toLowerCase() + YAML);
            String functions = functionsByResource.get(kind.toLowerCase() + YAML);
            unusedUserTemplates.remove(kind.toLowerCase() + YAML);

            // Adapt the values tag to Helm standards:
            String adaptedString = Serialization.yamlMapper().writeValueAsString(resource);
            if (functions != null) {
                adaptedString = functions + System.lineSeparator() + adaptedString;
            }

            // Add if statements at resource level
            for (Map.Entry<String, AddIfStatementConfig> addIfStatement : helmConfig.addIfStatement().entrySet()) {
                AddIfStatementConfig addIfStatementConfig = addIfStatement.getValue();
                if ((addIfStatementConfig.onResourceKind().isEmpty()
                        || addIfStatementConfig.onResourceKind().get().equals(kind))
                        && (addIfStatementConfig.onResourceName().isEmpty()
                                || addIfStatementConfig.onResourceName().get().equals(getNameFromResource(resource)))) {
                    String propertyName = addIfStatementConfig.property().orElse(addIfStatement.getKey());
                    String property = deductProperty(helmConfig, propertyName);

                    adaptedString = String.format(IF_STATEMENT_START_TAG, property)
                            + System.lineSeparator()
                            + adaptedString
                            + System.lineSeparator()
                            + TEMPLATE_FUNCTION_END_TAG
                            + System.lineSeparator();
                }
            }

            adaptedString = applyKnownPatterns(adaptedString);

            writeFile(adaptedString, targetFile);
            templates.put(targetFile.toString(), adaptedString);
        }

        for (String unusedUserTemplate : unusedUserTemplates) {
            LOGGER.warn(String.format("The user template '%s' was ignored because there is no generated resource "
                    + "of kind '%s'. To add new resources, use 'src/main/kubernetes/kubernetes.yml' instead.",
                    inputDir.resolve(TEMPLATES).resolve(unusedUserTemplate),
                    StringUtils.removeEnd(unusedUserTemplate, YAML)));
        }

        if (!additionalTemplates.isEmpty()) {
            for (Map.Entry<String, byte[]> additionalTemplate : additionalTemplates.entrySet()) {
                Path targetFile = templatesDir.resolve(additionalTemplate.getKey());
                String content = new String(additionalTemplate.getValue());

                String processedContent = processAdditionalTemplateContent(content, helmConfig);
                writeFile(processedContent, targetFile);
                templates.put(targetFile.toString(), processedContent);
            }
        }

        return templates;
    }

    /**
     * Processes an additional template by applying user-defined expressions.
     * Supports both plain YAML (parsed via YAMLPath) and Helm templates (string-based replacement).
     *
     * @param content the raw template content
     * @param helmConfig the Helm chart configuration containing expressions
     * @return the processed template content
     * @throws IOException if serialization fails
     */
    private String processAdditionalTemplateContent(String content, HelmChartConfig helmConfig) throws IOException {
        if (helmConfig.expressions() == null || helmConfig.expressions().isEmpty()) {
            return content;
        }

        // Detect Helm template syntax ({{ ... }})
        if (content.contains("{{")) {
            return applyExpressionsToHelmTemplate(content, helmConfig.expressions());
        }

        // Plain YAML - parse and apply via YAMLPath
        List<Map<Object, Object>> resources = deserializeResources(content);
        if (resources.isEmpty()) {
            return content;
        }

        StringBuilder result = new StringBuilder();
        boolean first = true;
        for (Map<Object, Object> resource : resources) {
            applyExpressionsToResource(resource, helmConfig.expressions());

            ensureServiceAccountSubjectNamespaceIsPopulated(resource);

            String kind = (String) resource.get(KIND);
            String adaptedString = Serialization.yamlMapper().writeValueAsString(resource);

            for (Map.Entry<String, AddIfStatementConfig> addIfStatement : helmConfig.addIfStatement().entrySet()) {
                AddIfStatementConfig addIfStatementConfig = addIfStatement.getValue();
                if ((addIfStatementConfig.onResourceKind().isEmpty()
                        || addIfStatementConfig.onResourceKind().get().equals(kind))
                        && (addIfStatementConfig.onResourceName().isEmpty()
                                || addIfStatementConfig.onResourceName().get()
                                        .equals(getNameFromResource(resource)))) {
                    String propertyName = addIfStatementConfig.property().orElse(addIfStatement.getKey());
                    String property = deductProperty(helmConfig, propertyName);

                    adaptedString = String.format(IF_STATEMENT_START_TAG, property)
                            + System.lineSeparator()
                            + adaptedString
                            + System.lineSeparator()
                            + TEMPLATE_FUNCTION_END_TAG
                            + System.lineSeparator();
                }
            }

            adaptedString = applyKnownPatterns(adaptedString);

            if (!first) {
                result.append("---\n");
            }
            first = false;
            result.append(adaptedString);
        }
        return result.toString();
    }

    /**
     * https://github.com/wanaku-ai/wanaku/issues/1376
     * Applies expressions to a Helm template using string-based replacement.
     * This handles templates that already contain Helm directives ({{ ... }}).
     * The content is split into document segments (delimited by "---" separators and Helm control-flow
     * directives such as "{{ if }}"/"{{ else }}"/"{{ end }}") and the conditions of the YAMLPath selector
     * (e.g. "kind == ClusterRoleBinding && metadata.name == foo") are evaluated against each segment, so an
     * expression only rewrites the documents it selects.
     *
     * @param content the Helm template content
     * @param expressions the configured expressions
     * @return the processed template content
     */
    private String applyExpressionsToHelmTemplate(String content, Map<String, ExpressionConfig> expressions) {
        String result = content;
        for (Map.Entry<String, ExpressionConfig> entry : expressions.entrySet()) {
            String expression = entry.getValue().expression();
            if (expression == null) {
                continue;
            }

            for (String path : getExpressionPaths(entry.getKey(), entry.getValue())) {
                // Extract the field name from YAMLPath (e.g., ".roleRef.name" from "(kind == ClusterRoleBinding).roleRef.name")
                String fieldPath = extractFieldPath(path);
                if (fieldPath == null) {
                    continue;
                }

                List<PathCondition> conditions = extractPathConditions(path);
                if (conditions == null) {
                    LOGGER.info(String.format("Skipping expression with path '%s' for the Helm template content: "
                            + "the path conditions cannot be evaluated on templates containing Helm directives", path));
                    continue;
                }

                result = replaceFieldInMatchingDocuments(result, conditions, fieldPath, expression);
            }
        }
        return result;
    }

    /**
     * Fails fast when an expression does not define any path, even if no resource is generated.
     */
    private static void validateExpressions(HelmChartConfig helmConfig) {
        if (helmConfig.expressions() != null) {
            helmConfig.expressions().forEach(QuarkusHelmWriterSessionListener::getExpressionPaths);
        }
    }

    /**
     * Applies the user-defined expressions to a resource using YAMLPath.
     */
    private static void applyExpressionsToResource(Map<Object, Object> resource, Map<String, ExpressionConfig> expressions) {
        if (expressions == null || expressions.isEmpty()) {
            return;
        }

        YamlExpressionParser parser = new YamlExpressionParser(Arrays.asList(resource));
        for (Map.Entry<String, ExpressionConfig> entry : expressions.entrySet()) {
            ExpressionConfig expressionConfig = entry.getValue();
            if (expressionConfig.expression() == null) {
                continue;
            }

            for (String path : getExpressionPaths(entry.getKey(), expressionConfig)) {
                readAndSet(parser, path, expressionConfig.expression(), expressionConfig.createIfMissing());
            }
        }
    }

    /**
     * Resolves the YAMLPath paths of an expression from either the `path` or the `paths` property, keeping the order
     * and discarding duplicates. Setting both properties, or none of them, is a misconfiguration.
     *
     * @param name the name of the expression in the configuration, used to report misconfigurations
     * @param expressionConfig the expression configuration
     * @return the paths where the expression must be applied
     */
    static List<String> getExpressionPaths(String name, ExpressionConfig expressionConfig) {
        Set<String> paths = new LinkedHashSet<>();
        addExpressionPath(paths, expressionConfig.path() == null ? null : expressionConfig.path().orElse(null));
        boolean hasPath = !paths.isEmpty();
        if (expressionConfig.paths() != null) {
            for (String path : expressionConfig.paths().orElse(Collections.emptyList())) {
                addExpressionPath(paths, path);
            }
        }

        if (hasPath && expressionConfig.paths() != null && expressionConfig.paths().isPresent()) {
            throw new IllegalStateException(String.format("The expression '%s' defines both "
                    + "'quarkus.helm.expressions.%s.path' and 'quarkus.helm.expressions.%s.paths'. Set only one of them.",
                    name, name, name));
        }

        if (paths.isEmpty()) {
            throw new IllegalStateException(String.format("The expression '%s' does not define where to be applied. "
                    + "Set either 'quarkus.helm.expressions.%s.path' or 'quarkus.helm.expressions.%s.paths'.",
                    name, name, name));
        }

        return new ArrayList<>(paths);
    }

    private static void addExpressionPath(Set<String> paths, String path) {
        if (path != null && !path.isBlank()) {
            paths.add(path.trim());
        }
    }

    /**
     * Extracts the "field == value" conditions from a YAMLPath selector.
     * E.g., "(kind == ClusterRoleBinding && metadata.name == foo).roleRef.name" ->
     * [kind == ClusterRoleBinding, metadata.name == foo]
     *
     * @param yamlPath the YAMLPath expression
     * @return the conditions (empty when the selector has none), or null when the selector uses features that
     *         cannot be evaluated with the line-based strategy (e.g. "||", "!=", nested selectors)
     */
    private List<PathCondition> extractPathConditions(String yamlPath) {
        int firstParen = yamlPath.indexOf('(');
        int lastParen = yamlPath.lastIndexOf(')');
        if (firstParen < 0 || lastParen < firstParen) {
            return Collections.emptyList();
        }

        String selector = yamlPath.substring(firstParen + 1, lastParen).trim();
        if (selector.isEmpty()) {
            return Collections.emptyList();
        }
        if (selector.contains("||") || selector.contains("!=") || selector.contains("(")) {
            return null;
        }

        List<PathCondition> conditions = new ArrayList<>();
        for (String term : selector.split("&&")) {
            String[] operands = term.split("==");
            if (operands.length != 2) {
                return null;
            }
            conditions.add(new PathCondition(operands[0].trim(), stripQuotes(operands[1].trim())));
        }
        return conditions;
    }

    /**
     * Splits the template content into document segments and rewrites the field only in the segments that
     * satisfy all the path conditions. Segment boundaries are YAML document separators ("---") and Helm
     * control-flow directives, so each branch of a "{{ if }}/{{ else }}/{{ end }}" block is evaluated on its own.
     */
    private String replaceFieldInMatchingDocuments(String content, List<PathCondition> conditions, String fieldPath,
            String expression) {
        String[] lines = content.split("\n", -1);
        List<String> output = new ArrayList<>(lines.length);
        List<String> segment = new ArrayList<>();

        for (String line : lines) {
            if (isDocumentBoundary(line.trim())) {
                flushSegment(output, segment, conditions, fieldPath, expression);
                output.add(line);
            } else {
                segment.add(line);
            }
        }
        flushSegment(output, segment, conditions, fieldPath, expression);

        return String.join("\n", output);
    }

    private void flushSegment(List<String> output, List<String> segment, List<PathCondition> conditions, String fieldPath,
            String expression) {
        if (segment.isEmpty()) {
            return;
        }

        boolean matches = conditions.stream().allMatch(condition -> condition.matches(segment));
        if (matches) {
            String replaced = replaceFieldInHelmTemplate(String.join("\n", segment), fieldPath, expression);
            output.addAll(Arrays.asList(replaced.split("\n", -1)));
        } else {
            output.addAll(segment);
        }
        segment.clear();
    }

    private boolean isDocumentBoundary(String trimmedLine) {
        if (trimmedLine.equals("---") || trimmedLine.startsWith("--- ")) {
            return true;
        }

        // Helm control-flow directives delimit the alternative documents generated within conditional blocks
        if (trimmedLine.startsWith("{{")) {
            String directive = trimmedLine.substring(2);
            if (directive.startsWith("-")) {
                directive = directive.substring(1);
            }
            directive = directive.trim();
            return directive.startsWith("if ") || directive.startsWith("else") || directive.startsWith("end")
                    || directive.startsWith("range ");
        }

        return false;
    }

    /**
     * Resolves a dotted scalar path (e.g. "metadata.name") against the lines of a document segment using
     * indentation-aware traversal.
     *
     * @return the scalar value, or null when the field is absent or its value contains Helm directives
     */
    private static String resolveScalar(List<String> lines, String dottedPath) {
        String[] parts = dottedPath.split("\\.");
        int parentIndent = -1;
        int partIndex = 0;

        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("{{")) {
                continue;
            }

            int indent = line.length() - line.stripLeading().length();
            if (partIndex > 0 && indent <= parentIndent) {
                // left the block of the previously matched part without finding the field
                return null;
            }

            if (trimmed.equals(parts[partIndex] + ":") || trimmed.startsWith(parts[partIndex] + ": ")) {
                if (partIndex == parts.length - 1) {
                    String value = trimmed.substring(parts[partIndex].length() + 1).trim();
                    if (value.isEmpty() || value.contains("{{")) {
                        return null;
                    }
                    return stripQuotes(value);
                }
                parentIndent = indent;
                partIndex++;
            }
        }

        return null;
    }

    private static String stripQuotes(String value) {
        if (value.length() >= 2
                && ((value.startsWith("\"") && value.endsWith("\"")) || (value.startsWith("'") && value.endsWith("'")))) {
            return value.substring(1, value.length() - 1);
        }
        return value;
    }

    /**
     * A single "field == value" condition from a YAMLPath selector, evaluated against the lines of a document
     * segment.
     */
    private static class PathCondition {
        private final String fieldPath;
        private final String expectedValue;

        PathCondition(String fieldPath, String expectedValue) {
            this.fieldPath = fieldPath;
            this.expectedValue = expectedValue;
        }

        boolean matches(List<String> documentLines) {
            return expectedValue.equals(resolveScalar(documentLines, fieldPath));
        }
    }

    /**
     * Extracts the field path from a YAMLPath expression.
     * E.g., "(kind == ClusterRoleBinding && metadata.name == foo).roleRef.name" -> "roleRef.name"
     *
     * @param yamlPath the YAMLPath expression
     * @return the field path after the last ')', or null if not found
     */
    private String extractFieldPath(String yamlPath) {
        int lastParen = yamlPath.lastIndexOf(')');
        if (lastParen >= 0 && lastParen + 1 < yamlPath.length()) {
            String after = yamlPath.substring(lastParen + 1).trim();
            if (after.startsWith(".")) {
                return after.substring(1);
            }
            return after;
        }
        return null;
    }

    /**
     * Replaces a field value in a Helm template using regex.
     * Matches YAML key: value patterns and replaces the value.
     *
     * @param content the template content
     * @param fieldPath the dot-notation field path (e.g., "roleRef.name")
     * @param expression the Helm expression to insert
     * @return the modified content
     */
    private String replaceFieldInHelmTemplate(String content, String fieldPath, String expression) {
        String[] parts = fieldPath.split("\\.");
        if (parts.length == 0) {
            return content;
        }

        String parentField = parts[0];
        String targetField = parts[parts.length - 1];
        String replacement = targetField + ": " + expression;

        String[] lines = content.split("\n", -1);
        return processLinesForFieldReplacement(lines, parentField, targetField, replacement);
    }

    private String processLinesForFieldReplacement(String[] lines, String parentField, String targetField, String replacement) {
        StringBuilder result = new StringBuilder();
        BlockTracker tracker = new BlockTracker(parentField);

        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String trimmed = line.trim();

            tracker.updateState(trimmed, line.length() - trimmed.length());

            if (tracker.isInParentBlock() && isTargetFieldLine(trimmed, targetField)) {
                int indent = line.length() - trimmed.length();
                result.append(" ".repeat(indent)).append(replacement);
            } else {
                result.append(line);
            }

            if (i < lines.length - 1) {
                result.append("\n");
            }
        }

        return result.toString();
    }

    private boolean isTargetFieldLine(String trimmed, String targetField) {
        return trimmed.startsWith(targetField + ":") && !trimmed.startsWith(targetField + "-");
    }

    /**
     * Tracks whether we're inside a parent YAML block (e.g., "roleRef:") by monitoring indentation levels.
     */
    private static class BlockTracker {
        private final String parentField;
        private boolean inParentBlock = false;
        private int parentIndent = -1;

        BlockTracker(String parentField) {
            this.parentField = parentField;
        }

        void updateState(String trimmedLine, int currentIndent) {
            if (isParentFieldLine(trimmedLine)) {
                inParentBlock = true;
                parentIndent = currentIndent;
            } else if (inParentBlock && hasExitedBlock(currentIndent, trimmedLine)) {
                inParentBlock = false;
            }
        }

        private boolean isParentFieldLine(String trimmed) {
            return trimmed.equals(parentField + ":") || trimmed.startsWith(parentField + ": ");
        }

        private boolean hasExitedBlock(int currentIndent, String trimmed) {
            return currentIndent <= parentIndent && !trimmed.isEmpty();
        }

        boolean isInParentBlock() {
            return inParentBlock;
        }
    }

    private List<Map<Object, Object>> deserializeResources(String content) {
        try {
            YamlExpressionParser parser = YamlPath.from(new ByteArrayInputStream(content.getBytes()));
            return parser.getResources();
        } catch (Exception e) {
            LOGGER.info(
                    "Could not parse additional template content as YAML, skipping expression processing: " + e.getMessage());
            return Collections.emptyList();
        }
    }

    /**
     * Service account is always namespaced, so for the resources which subjects don't define the namespace, populate
     * the namespace with Helm's .Release.Namespace.
     *
     * @param resource resource which subject ServiceAccounts to check
     */
    private static void ensureServiceAccountSubjectNamespaceIsPopulated(Map<Object, Object> resource) {
        Object subjectsObj = resource.get("subjects");
        if (subjectsObj instanceof List) {
            for (Object subjectObj : (List<?>) subjectsObj) {
                if (subjectObj instanceof Map) {
                    @SuppressWarnings("unchecked")
                    Map<Object, Object> subject = (Map<Object, Object>) subjectObj;
                    if ("ServiceAccount".equals(subject.get("kind")) && !subject.containsKey("namespace")) {
                        subject.put("namespace", "{{ .Release.Namespace }}");
                    }
                }
            }
        }
    }

    private String getNameFromResource(Map<Object, Object> resource) {
        Object metadata = resource.get(METADATA);
        if (metadata != null && metadata instanceof Map) {
            Object name = ((Map) metadata).get(NAME);
            if (name != null) {
                return name.toString();
            }
        }

        return null;
    }

    boolean isReplaced(String kind, String name,
            List<AdditionalHelmTemplateBuildItem.ReplacedResource> replacedResources) {
        return replacedResources.stream()
                .anyMatch(replaced -> replaced.kind().equals(kind) && replaced.name().equals(name));
    }

    private Map<String, String> processUserDefinedTemplates(Path inputDir, Map<String, String> templates, Path templatesDir)
            throws IOException {
        Map<String, String> functionsByResource = new HashMap<>();

        File inputTemplates = inputDir.resolve(TEMPLATES).toFile();
        if (inputTemplates.exists()) {
            File[] userTemplates = inputTemplates.listFiles();
            for (File userTemplateFile : userTemplates) {
                if (userTemplateFile.getName().startsWith(HELM_HELPER_PREFIX)) {
                    // it's a helper Helm file, include as it is
                    Path output = templatesDir.resolve(userTemplateFile.getName());
                    Files.copy(new FileInputStream(userTemplateFile), output);
                    templates.put(output.toString(), EMPTY);
                } else {
                    // it's a resource template, let's extract only the template functions and include
                    // it into the generated file later.
                    String[] userResource = FileUtils.lines(userTemplateFile);

                    StringBuilder sb = new StringBuilder();
                    boolean isFunction = false;
                    for (String lineUserResource : userResource) {
                        if (lineUserResource.contains(TEMPLATE_FUNCTION_START_TAG) || isFunction) {
                            isFunction = !lineUserResource.contains(TEMPLATE_FUNCTION_END_TAG);
                            sb.append(lineUserResource + System.lineSeparator());
                        }
                    }

                    if (sb.length() == 0) {
                        LOGGER.warn(String.format("The user template '%s' was ignored because it does not contain "
                                + "any template function. Only the '{{- define }}' blocks of these files are added "
                                + "to the generated resource of the same kind.", userTemplateFile));
                        continue;
                    }

                    functionsByResource.put(userTemplateFile.getName(), sb.toString());
                }
            }
        }
        return functionsByResource;
    }

    private ValuesHolder populateValuesFromConfig(HelmChartConfig helmConfig, Path inputDir, boolean crdsAsTemplates) {
        ValuesHolder values = new ValuesHolder();

        // Populate expressions from conditions
        for (Map.Entry<String, HelmDependencyConfig> dependency : helmConfig.dependencies().entrySet()) {
            dependency.getValue().condition().ifPresent(condition -> {
                String dependencyName = dependency.getValue().name().orElse(dependency.getKey());
                String propertyName = deductProperty(helmConfig, condition);
                ConfigReference configReference = new ConfigReference.Builder(propertyName, new String[0])
                        .withDescription("Flag to enable/disable the dependency '" + dependencyName + "'")
                        .build();
                values.put(propertyName, configReference, true);
            });
        }

        // Populate if statements expressions
        for (Map.Entry<String, AddIfStatementConfig> addIfStatement : helmConfig.addIfStatement().entrySet()) {
            String property = addIfStatement.getValue().property().orElse(addIfStatement.getKey());
            String propertyName = deductProperty(helmConfig, property);
            ConfigReference configReference = new ConfigReference.Builder(propertyName, new String[0])
                    .withDescription(addIfStatement.getValue().description())
                    .withValue(addIfStatement.getValue().withDefaultValue())
                    .build();
            values.put(propertyName, configReference);
        }

        // Populate the flag to install the CRDs
        if (crdsAsTemplates) {
            String propertyName = deductProperty(helmConfig, helmConfig.crds().property());
            ConfigReference configReference = new ConfigReference.Builder(propertyName, new String[0])
                    .withDescription(CRDS_INSTALL_DESCRIPTION)
                    .withValue(true)
                    .build();
            values.put(propertyName, configReference);
        }

        // Populate from custom `values.yaml` file if exists
        File templateValuesFile = inputDir.resolve(VALUES + YAML).toFile();
        if (templateValuesFile.exists()) {
            Map<String, Object> yaml = toPlainMap(Serialization.unmarshal(templateValuesFile,
                    new TypeReference<Map<String, Object>>() {
                    }));

            for (Map.Entry<String, Object> entry : yaml.entrySet()) {
                Object value = entry.getValue();
                // when there are spaces, we need to preserve the double quotes.
                if (entry.getValue() instanceof String str && str.contains(" ")) {
                    value = SEPARATOR_QUOTES + str + SEPARATOR_QUOTES;
                }

                ConfigReference configReference = new ConfigReference.Builder(entry.getKey(), new String[0])
                        .withValue(value)
                        .build();
                values.put(entry.getKey(), configReference);
            }
        }

        return values;
    }

    private List<Map<Object, Object>> populateValuesFromConfigReferences(HelmChartConfig helmConfig,
            Map<String, byte[]> generatedFiles,
            ValuesHolder values,
            List<ConfigReference> valuesReferencesFromDecorators) throws IOException {
        // Only the users' value references can create the missing fields in the resources.
        Map<ConfigReference, Optional<Boolean>> createIfMissingByReference = new IdentityHashMap<>();
        List<ConfigReference> valuesReferencesFromUser = new ArrayList<>();
        for (Map.Entry<String, ValueReferenceConfig> e : helmConfig.values().entrySet()) {
            ConfigReference valueReference = new ConfigReference.Builder(e.getValue().property().orElse(e.getKey()),
                    e.getValue().paths().map(l -> l.toArray(new String[0])).orElse(new String[0]))
                    .withValue(toValue(e.getValue()))
                    .withDescription(e.getValue().description().orElse(EMPTY))
                    .withExpression(e.getValue().expression().orElse(null))
                    .withProfile(e.getValue().profile().orElse(null))
                    .withRequired(e.getValue().required())
                    .withPattern(e.getValue().pattern().orElse(null))
                    .withMaximum(e.getValue().maximum().orElse(Integer.MAX_VALUE))
                    .withMinimum(e.getValue().minimum().orElse(Integer.MIN_VALUE))
                    .build();
            valuesReferencesFromUser.add(valueReference);
            createIfMissingByReference.put(valueReference, e.getValue().createIfMissing());
        }

        List<Map<Object, Object>> allResources = new LinkedList<>();
        for (Map.Entry<String, byte[]> generatedFile : generatedFiles.entrySet()) {
            if (!generatedFile.getKey().toLowerCase().matches(YAML_REG_EXP)) {
                continue;
            }

            // Read helm expression parsers
            YamlExpressionParser parser = YamlPath.from(new ByteArrayInputStream(generatedFile.getValue()));

            // Seen lookup by default values.yaml file.
            Map<String, Object> seen = new HashMap<>();
            Set<String> paths = new HashSet<>();

            // Merge all values references in order: first the users' and then the decorators'.
            List<ConfigReference> valuesReferences = new ArrayList<>();
            valuesReferences.addAll(valuesReferencesFromUser);
            valuesReferences.addAll(valuesReferencesFromDecorators);

            // First, process the non-environmental properties
            for (ConfigReference valueReference : valuesReferences) {
                if (!valueIsEnvironmentProperty(valueReference)) {
                    String valueReferenceProperty = deductProperty(helmConfig, valueReference.getProperty());

                    processValueReference(valueReferenceProperty, valueReference.getValue(), valueReference, values, parser,
                            seen, paths, EMPTY, createIfMissingByReference.getOrDefault(valueReference, Optional.of(false)));
                }
            }

            // Next, process the environmental properties, so we can decide if it's a property coming from values.yaml or not.
            for (ConfigReference valueReference : valuesReferences) {
                if (valueIsEnvironmentProperty(valueReference)) {
                    // Dekorate provides a reference to the `value` field of all the env vars, including the ones that
                    // are mapped from a Secret or ConfigMap key (`valueFrom`), where the value is the name of the key.
                    // These references point to a field that does not exist, so they must not be added to the values.
                    if (!createIfMissingByReference.containsKey(valueReference)
                            && !anyPathExists(parser, valueReference)) {
                        continue;
                    }

                    String valueReferenceProperty = deductProperty(helmConfig, valueReference.getProperty());
                    Object valueReferenceValue = valueReference.getValue();
                    String environmentProperty = getEnvironmentPropertyName(valueReference);

                    // Try to find the value from the current values
                    Map<String, ValuesHolder.HelmValueHolder> current = values.get(valueReference.getProfile());
                    for (Map.Entry<String, ValuesHolder.HelmValueHolder> currentValue : current.entrySet()) {
                        if (currentValue.getKey().endsWith(environmentProperty)) {
                            // found, we use this value instead of generating an additional envs.xxx=yyy property
                            valueReferenceProperty = currentValue.getKey();
                            valueReferenceValue = currentValue.getValue().value;
                            break;
                        }
                    }

                    processValueReference(valueReferenceProperty, valueReferenceValue, valueReference, values, parser, seen,
                            paths, QUOTE_CONVERSION,
                            createIfMissingByReference.getOrDefault(valueReference, Optional.of(false)));
                }
            }

            allResources.addAll(parser.getResources());
        }

        return allResources;
    }

    private boolean valueIsEnvironmentProperty(ConfigReference valueReference) {
        return valueReference.getProperty().contains(ENVIRONMENT_PROPERTY_GROUP);
    }

    private boolean anyPathExists(YamlExpressionParser parser, ConfigReference valueReference) {
        String[] paths = valueReference.getPaths();
        if (paths == null || paths.length == 0) {
            // the reference is not bound to any field of the resources.
            return true;
        }

        for (String path : paths) {
            if (!parser.read(path).isEmpty()) {
                return true;
            }
        }

        return false;
    }

    private String getEnvironmentPropertyName(ConfigReference valueReference) {
        String property = valueReference.getProperty();
        int index = valueReference.getProperty().indexOf(ENVIRONMENT_PROPERTY_GROUP);
        if (index >= 0) {
            property = property.substring(index + ENVIRONMENT_PROPERTY_GROUP.length());
        }

        return property;
    }

    private void processValueReference(String property, Object value, ConfigReference valueReference, ValuesHolder values,
            YamlExpressionParser parser, Map<String, Object> seen, Set<String> paths, String defaultConversion,
            Optional<Boolean> createIfMissing) {

        String profile = valueReference.getProfile();
        if (valueReference.getPaths() != null && valueReference.getPaths().length > 0) {
            for (String path : valueReference.getPaths()) {
                Object found = seen.get(property);

                if (paths.contains(path) && found != null) {
                    // path was already processed. Skipping.
                    continue;
                }

                if (found == null) {
                    found = read(parser, path);
                    paths.add(path);
                }

                Object actualValue = Optional.ofNullable(value).orElse(found);

                if (actualValue != null) {
                    if (found == null && value != null && shouldCreatePathIfMissing(path, createIfMissing)) {
                        createPathIfMissing(parser, path);
                    }

                    set(parser, path, toExpression(property, value, found, valueReference, defaultConversion));
                    values.putIfAbsent(property, valueReference, actualValue, profile);
                    if (StringUtils.isEmpty(profile)) {
                        seen.putIfAbsent(property, actualValue);
                    }
                }
            }
        } else {
            values.putIfAbsent(property, valueReference, value, profile);
            if (StringUtils.isEmpty(profile)) {
                seen.putIfAbsent(property, value);
            }
        }
    }

    private Map<String, String> createChartYaml(String name, HelmChartConfig helmConfig, Project project,
            Path inputDir, Path outputDir)
            throws IOException {
        final Chart chart = new Chart();
        chart.setName(name);
        chart.setVersion(getVersion(helmConfig, project));
        helmConfig.description().ifPresent(chart::setDescription);
        helmConfig.home().ifPresent(chart::setHome);
        helmConfig.sources().ifPresent(chart::setSources);
        chart.setMaintainers(helmConfig.maintainers().entrySet()
                .stream()
                .map(e -> new Maintainer(e.getValue().name().orElse(e.getKey()), e.getValue().email().orElse(EMPTY),
                        e.getValue().url().orElse(EMPTY)))
                .collect(Collectors.toList()));
        helmConfig.icon().ifPresent(chart::setIcon);
        chart.setApiVersion(helmConfig.apiVersion());
        helmConfig.condition().ifPresent(chart::setCondition);
        helmConfig.tags().ifPresent(chart::setTags);
        helmConfig.appVersion().ifPresent(chart::setAppVersion);
        helmConfig.deprecated().ifPresent(chart::setDeprecated);
        chart.setAnnotations(helmConfig.annotations());
        helmConfig.kubeVersion().ifPresent(chart::setKubeVersion);
        helmConfig.keywords().ifPresent(chart::setKeywords);
        chart.setDependencies(helmConfig.dependencies().entrySet().stream()
                .map(d -> new HelmDependency(d.getValue().name().orElse(d.getKey()),
                        d.getValue().alias().orElse(d.getValue().name().orElse(d.getKey())),
                        d.getValue().version(),
                        d.getValue().repository(),
                        d.getValue().condition().orElse(EMPTY),
                        d.getValue().tags().map(l -> l.toArray(new String[0])).orElse(new String[0]),
                        d.getValue().enabled().orElse(true)))
                .collect(Collectors.toList()));
        helmConfig.type().ifPresent(chart::setType);

        Path yml = getChartOutputDir(name, outputDir).resolve(CHART_FILENAME).normalize();
        File userChartFile = inputDir.resolve(CHART_FILENAME).toFile();
        Object chartContent = chart;
        if (userChartFile.exists()) {
            chartContent = mergeWithFileIfExists(inputDir, CHART_FILENAME,
                    toMultiValueUnsortedMap(Serialization.yamlMapper().readValue(Serialization.asYaml(chart), Map.class)));
        }

        return writeFileAsYaml(chartContent, yml);
    }

    private Map<String, String> writeFileAsYaml(Object data, Path file) throws IOException {
        String value = Serialization.asYaml(data);
        return writeFile(applyKnownPatterns(value), file);
    }

    private Map<String, String> writeFileAsJson(Object data, Path file) throws IOException {
        String value = Serialization.asJson(data);
        return writeFile(applyKnownPatterns(value), file);
    }

    private Map<String, String> writeFile(String value, Path file) throws IOException {
        try (FileWriter writer = new FileWriter(file.toFile(), APPEND)) {
            writer.write(value);
            return Collections.singletonMap(file.toString(), value);
        }
    }

    private Path getChartOutputDir(String name, Path outputDir) {
        return outputDir.resolve(name);
    }

    private Object toValue(ValueReferenceConfig v) {
        if (v.valueAsInt().isPresent()) {
            return v.valueAsInt().get();
        } else if (v.valueAsBool().isPresent()) {
            return v.valueAsBool().get();
        } else if (!v.valueAsMap().isEmpty()) {
            return v.valueAsMap();
        } else if (v.valueAsList().isPresent()) {
            return v.valueAsList().get();
        }

        return v.value().orElse(null);
    }

    private static String applyKnownPatterns(String adaptedString) {
        adaptedString = adaptedString
                .replaceAll(Pattern.quote("\"" + START_TAG), START_TAG)
                .replaceAll(Pattern.quote(END_TAG + "\""), END_TAG)
                .replaceAll("\"" + START_EXPRESSION_TOKEN, EMPTY)
                .replaceAll(END_EXPRESSION_TOKEN + "\"", EMPTY)
                .replaceAll(SEPARATOR_QUOTES, "\"")
                .replaceAll(SEPARATOR_TOKEN, System.lineSeparator())
                // replace randomly escape characters that is entered by Jackson readTree method:
                .replaceAll("\\\\\\n(\\s)*\\\\", EMPTY);
        return adaptedString;
    }
}
