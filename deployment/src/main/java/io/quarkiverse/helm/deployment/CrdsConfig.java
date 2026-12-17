package io.quarkiverse.helm.deployment;

import io.smallrye.config.WithDefault;

public interface CrdsConfig {
    /**
     * How the Custom Resource Definitions (CRDs) are added to the chart. With `crds-directory`, the CRDs are written into
     * the `crds` directory of the chart: Helm installs them only once, and `helm upgrade` never updates them. With
     * `templates`, the CRDs are written into the `files/crds` directory and rendered by the `templates/crds.yaml`
     * template as regular resources, so that `helm upgrade` updates them. In this mode, the CRDs are only installed
     * when the `crds.install` value is true (the default).
     */
    @WithDefault("crds-directory")
    CrdsMode mode();

    /**
     * Whether the CRDs are annotated with `helm.sh/resource-policy: keep`, so that `helm uninstall` does not delete them
     * (and the custom resources along with them). It is only used when the mode is `templates`.
     */
    @WithDefault("true")
    boolean keep();
}
