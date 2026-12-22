package io.quarkiverse.helm;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import io.quarkiverse.helm.spi.HelmChartBuildItem;
import io.quarkus.bootstrap.BootstrapAppModelFactory;
import io.quarkus.bootstrap.BootstrapException;
import io.quarkus.bootstrap.app.ApplicationModelSerializer;
import io.quarkus.bootstrap.app.AugmentAction;
import io.quarkus.bootstrap.app.CuratedApplication;
import io.quarkus.bootstrap.app.QuarkusBootstrap;
import io.quarkus.bootstrap.model.ApplicationModel;
import io.quarkus.deployment.builditem.GeneratedFileSystemResourceBuildItem;
import io.quarkus.devtools.project.BuildTool;
import io.quarkus.devtools.project.QuarkusProjectHelper;
import io.quarkus.kubernetes.spi.GeneratedKubernetesResourceBuildItem;
import io.quarkus.maven.dependency.ArtifactDependency;
import io.quarkus.maven.dependency.Dependency;
import io.smallrye.config.source.yaml.YamlConfigSource;
import picocli.CommandLine.Command;
import picocli.CommandLine.ExitCode;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

@Command(name = "generate", sortOptions = false, mixinStandardHelpOptions = false, header = "Generate Helm Chart for the current Quarkus project.", commandListHeading = "%nCommands:%n", synopsisHeading = "%nUsage: ", optionListHeading = "%nOptions:%n")
public class Generate implements Callable<Integer> {

    private static final ArtifactDependency QUARKUS_HELM = new ArtifactDependency("io.quarkiverse.helm", "quarkus-helm", null,
            "jar", Generate.getVersion());

    // Adds the extension (group id, artifact id and version) to the projects that use the Quarkus Gradle plugin
    private static final String GRADLE_INIT_SCRIPT = """
            allprojects {
                pluginManager.withPlugin('io.quarkus') {
                    dependencies.add('implementation', '%s:%s:%s')
                }
            }
            """;

    // The first execution of Gradle may need to download the distribution and the dependencies
    private static final Duration GRADLE_TIMEOUT = Duration.ofMinutes(10);

    // In Quarkus, the YAML configuration takes precedence over the application.properties file.
    private static final List<String> YAML_CONFIG_FILES = List.of("application.yml", "application.yaml");

    @Parameters(arity = "0..1", paramLabel = "GENERATION_PATH", description = " The path to generate the Helm Charts")
    Optional<String> generationPath = Optional.of(".helm");

    @Option(names = { "-h", "--help" }, usageHelp = true, description = "Display this help message.")
    public boolean help;

    public String[] getRequiredBuildItems() {
        return new String[] {
                GeneratedKubernetesResourceBuildItem.class.getName(),
                HelmChartBuildItem.class.getName(),
                GeneratedFileSystemResourceBuildItem.class.getName(),
        };
    };

    public Properties getBuildSystemProperties(Path outputDir) {
        Properties buildSystemProperties = new Properties();
        Path resourcesPath = getWorkingDirectory().resolve("src").resolve("main").resolve("resources");
        Path applicationPropertiesPath = resourcesPath.resolve("application.properties");
        if (Files.exists(applicationPropertiesPath)) {
            try (BufferedReader reader = Files.newBufferedReader(applicationPropertiesPath)) {
                buildSystemProperties.load(reader);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }
        for (String yamlConfigFile : YAML_CONFIG_FILES) {
            Path yamlConfigPath = resourcesPath.resolve(yamlConfigFile);
            if (Files.exists(yamlConfigPath)) {
                try {
                    buildSystemProperties.putAll(new YamlConfigSource(yamlConfigPath.toUri().toURL()).getProperties());
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            }
        }
        buildSystemProperties.put("quarkus.helm.enabled", "true");
        buildSystemProperties.put("quarkus.helm.output-directory", outputDir.toAbsolutePath().toString());
        return buildSystemProperties;
    }

    public List<Dependency> getProjectDependencies() {
        List<Dependency> dependencies = new ArrayList<>();
        dependencies.add(QUARKUS_HELM);
        try {
            BootstrapAppModelFactory.newInstance()
                    .setProjectRoot(getWorkingDirectory())
                    .setLocalProjectsDiscovery(true)
                    .resolveAppModel()
                    .getApplicationModel()
                    .getDependencies().forEach(d -> {
                        dependencies.add(new ArtifactDependency(d.getGroupId(), d.getArtifactId(), d.getClassifier(),
                                d.getType(), d.getVersion()));
                    });
        } catch (BootstrapException e) {
            //Ignore, as it's currently broken for gradle
        }

        // Also add quarkus-kubernetes if it does not exists
        if (dependencies.stream()
                .noneMatch(d -> d.getGroupId().equals("io.quarkus") && d.getArtifactId().equals("quarkus-kubernetes"))) {
            Optional<Dependency> quarkusCore = dependencies.stream()
                    .filter(d -> d.getGroupId().equals("io.quarkus") && d.getArtifactId().equals("quarkus-core")).findFirst();
            quarkusCore.ifPresent(d -> {
                dependencies.add(
                        new ArtifactDependency("io.quarkus", "quarkus-kubernetes", d.getClassifier(), d.getType(),
                                d.getVersion()));
            });
        }
        return dependencies;
    }

    public Integer call() {
        Path projectRoot = getWorkingDirectory();
        Path outputDir = generationPath.map(Paths::get).orElse(projectRoot.resolve(".helm"));

        BuildTool buildTool = QuarkusProjectHelper.detectExistingBuildTool(projectRoot);
        if (buildTool == null) {
            System.err.println("Unable to find a Quarkus project in: " + projectRoot.toAbsolutePath());
            return ExitCode.SOFTWARE;
        }
        boolean gradle = buildTool == BuildTool.GRADLE || buildTool == BuildTool.GRADLE_KOTLIN_DSL;
        if (buildTool != BuildTool.MAVEN && !gradle) {
            System.err.println("The generate command only supports Maven and Gradle projects, but found: " + buildTool);
            return ExitCode.SOFTWARE;
        }

        if (outputDir.toFile().exists() && !outputDir.toFile().isDirectory()) {
            System.err.println("Output directory is not a directory: " + outputDir);
            return ExitCode.SOFTWARE;
        }
        if (!outputDir.toFile().exists() && !outputDir.toFile().mkdirs()) {
            System.err.println("Failed to create output directory: " + outputDir);
            return ExitCode.SOFTWARE;
        }

        Path targetDirectory = projectRoot.resolve(buildTool.getBuildDirectory());
        QuarkusBootstrap.Builder bootstrapBuilder = QuarkusBootstrap.builder()
                .setMode(QuarkusBootstrap.Mode.PROD)
                .setBuildSystemProperties(getBuildSystemProperties(outputDir))
                .setApplicationRoot(getWorkingDirectory())
                .setProjectRoot(getWorkingDirectory())
                .setTargetDirectory(targetDirectory)
                .setIsolateDeployment(false)
                .setRebuild(true)
                .setTest(false)
                .setBaseClassLoader(ClassLoader.getSystemClassLoader());
        if (gradle) {
            ApplicationModel applicationModel = resolveGradleApplicationModel(projectRoot, targetDirectory);
            if (applicationModel == null) {
                return ExitCode.SOFTWARE;
            }
            bootstrapBuilder.setExistingModel(applicationModel);
        } else {
            bootstrapBuilder.setLocalProjectDiscovery(true)
                    .setForcedDependencies(getProjectDependencies());
        }
        QuarkusBootstrap quarkusBootstrap = bootstrapBuilder.build();

        // The location of the generated charts, in the form of: {platform}/{chart name}
        Map<String, String> generatedCharts = new LinkedHashMap<>();
        try (CuratedApplication curatedApplication = quarkusBootstrap.bootstrap()) {
            AugmentAction action = curatedApplication.createAugmentor();

            action.performCustomBuild(HelmHandler.class.getName(), new Consumer<List<HelmChartBuildItem>>() {
                @Override
                public void accept(List<HelmChartBuildItem> list) {
                    list.forEach(chart -> generatedCharts.put(chart.getDeploymentTarget(), chart.getName()));
                }
            }, getRequiredBuildItems());

        } catch (BootstrapException e) {
            System.err.println("Failed to resolve the application in: " + projectRoot.toAbsolutePath() + ": "
                    + getRootCause(e).getMessage());
            System.err.println("Make sure that the project is compiled before generating the Helm charts.");
            return ExitCode.SOFTWARE;
        } catch (RuntimeException e) {
            System.err.println("Failed to generate the Helm charts: " + getRootCause(e).getMessage());
            return ExitCode.SOFTWARE;
        }

        if (generatedCharts.isEmpty()) {
            System.out.println("No helm charts were generated for the project in: " + projectRoot.toAbsolutePath());
            return ExitCode.OK;
        }

        generatedCharts.forEach((platform, name) -> System.out.println(
                "Generated helm chart: " + outputDir.resolve(platform).resolve(name).toAbsolutePath()));
        return ExitCode.OK;
    }

    private static boolean usesHelmExtension(ApplicationModel applicationModel) {
        return applicationModel.getDependencies().stream()
                .anyMatch(d -> QUARKUS_HELM.getGroupId().equals(d.getGroupId())
                        && QUARKUS_HELM.getArtifactId().equals(d.getArtifactId()));
    }

    /**
     * Read the application model that the Quarkus Gradle plugin writes when the project is compiled. If the project does
     * not use the Quarkus Helm extension, the extension is added on the fly.
     *
     * @param projectRoot The root of the Gradle project
     * @param targetDirectory The build directory of the Gradle project
     * @return the application model, or null if it could not be resolved. In this case, the reason is already printed.
     */
    private static ApplicationModel resolveGradleApplicationModel(Path projectRoot, Path targetDirectory) {
        Path applicationModelPath = targetDirectory.resolve("quarkus").resolve("application-model")
                .resolve("quarkus-app-model.dat");
        if (!Files.exists(applicationModelPath)) {
            System.err.println("Unable to find the application model in: " + applicationModelPath.toAbsolutePath());
            System.err.println("Make sure that the project is compiled (for example, using `gradle classes`) "
                    + "and that it uses the default build directory.");
            return null;
        }
        try {
            ApplicationModel applicationModel = ApplicationModelSerializer.deserialize(applicationModelPath);
            if (usesHelmExtension(applicationModel)) {
                return applicationModel;
            }
            // Gradle resolves the application model, so the extension is added using an init script
            if (!addHelmExtensionToGradleProject(projectRoot)) {
                return null;
            }
            applicationModel = ApplicationModelSerializer.deserialize(applicationModelPath);
            if (!usesHelmExtension(applicationModel)) {
                System.err.println("Failed to add the " + QUARKUS_HELM.getGroupId() + ":" + QUARKUS_HELM.getArtifactId()
                        + " extension to the Gradle project. Add it to the project to generate the Helm charts.");
                return null;
            }
            return applicationModel;
        } catch (IOException e) {
            System.err.println("Failed to read the application model from: " + applicationModelPath.toAbsolutePath()
                    + ": " + e.getMessage());
            return null;
        }
    }

    /**
     * Compile the Gradle project with the Quarkus Helm extension added on the fly, so the application model that is
     * written by the Quarkus Gradle plugin includes it.
     *
     * @param projectRoot The root of the Gradle project
     * @return true if Gradle finished successfully
     */
    private static boolean addHelmExtensionToGradleProject(Path projectRoot) throws IOException {
        String gradleCommand = getGradleCommand(projectRoot);
        Path initScript = Files.createTempFile("quarkus-helm", ".init.gradle");
        Path output = Files.createTempFile("quarkus-helm", ".gradle.log");
        try {
            Files.writeString(initScript, String.format(GRADLE_INIT_SCRIPT, QUARKUS_HELM.getGroupId(),
                    QUARKUS_HELM.getArtifactId(), QUARKUS_HELM.getVersion()));
            Process process = new ProcessBuilder(gradleCommand, "--init-script", initScript.toAbsolutePath().toString(),
                    "--quiet", "classes")
                    .directory(projectRoot.toFile())
                    .redirectErrorStream(true)
                    .redirectOutput(output.toFile())
                    .start();
            if (!process.waitFor(GRADLE_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)) {
                ExecUtil.destroyProcess(process);
                System.err.println("Gradle did not finish in " + GRADLE_TIMEOUT.toMinutes() + " minutes when adding the "
                        + QUARKUS_HELM.getGroupId() + ":" + QUARKUS_HELM.getArtifactId() + " extension to the project.");
                return false;
            }
            if (process.exitValue() != 0) {
                System.err.println("Failed to add the " + QUARKUS_HELM.getGroupId() + ":" + QUARKUS_HELM.getArtifactId()
                        + " extension to the Gradle project:");
                System.err.println(Files.readString(output));
                return false;
            }
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (IOException e) {
            System.err.println("Failed to run " + gradleCommand + " to add the " + QUARKUS_HELM.getGroupId() + ":"
                    + QUARKUS_HELM.getArtifactId() + " extension to the Gradle project: " + e.getMessage());
            return false;
        } finally {
            Files.deleteIfExists(initScript);
            Files.deleteIfExists(output);
        }
    }

    /**
     * @return the Gradle wrapper of the project or of one of its parents, or the Gradle command if there is no wrapper.
     */
    private static String getGradleCommand(Path projectRoot) {
        boolean windows = System.getProperty("os.name", "").toLowerCase().contains("windows");
        String wrapper = windows ? "gradlew.bat" : "gradlew";
        for (Path dir = projectRoot.toAbsolutePath(); dir != null; dir = dir.getParent()) {
            Path candidate = dir.resolve(wrapper);
            if (Files.isRegularFile(candidate)) {
                return candidate.toString();
            }
        }
        return windows ? "gradle.bat" : "gradle";
    }

    private static Throwable getRootCause(Throwable e) {
        Throwable cause = e;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return cause;
    }

    protected Path getWorkingDirectory() {
        return Paths.get(System.getProperty("user.dir"));
    }

    private static String getVersion() {
        return read(Generate.class.getClassLoader().getResourceAsStream("version"));
    }

    private static String read(InputStream is) {
        try (BufferedReader buffer = new BufferedReader(new InputStreamReader(is))) {
            return buffer.lines().collect(Collectors.joining("\n"));
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }
}
