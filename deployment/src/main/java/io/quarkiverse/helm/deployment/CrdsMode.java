package io.quarkiverse.helm.deployment;

public enum CrdsMode {
    /**
     * The CRDs are written into the `crds` directory of the chart. Helm installs the CRDs of this directory only once: they
     * are never updated by `helm upgrade` and never deleted by `helm uninstall`.
     */
    CRDS_DIRECTORY,
    /**
     * The CRDs are rendered as regular chart templates, so that `helm upgrade` updates them.
     */
    TEMPLATES
}
