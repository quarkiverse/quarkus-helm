package io.quarkiverse.helm.deployment;

import java.util.List;
import java.util.Optional;

public interface ExpressionConfig {

    /**
     * The YAMLPath path where to include the template within the resource.
     * Either `path` or `paths` must be set, but not both.
     */
    Optional<String> path();

    /**
     * A comma-separated list of YAMLPath paths where to include the template within the resource.
     * Use it to apply the same expression to several places, instead of repeating the expression for each path.
     * Either `path` or `paths` must be set, but not both.
     */
    Optional<List<String>> paths();

    /**
     * The expression template to include.
     */
    String expression();

    /**
     * If true, the missing fields of the path will be created in the resources. If false, the expression will only replace
     * existing fields.
     * If not set, the missing fields will only be created when the path starts with a filter expression, for example:
     * `(kind == Deployment).spec.template.spec.restartPolicy`.
     */
    Optional<Boolean> createIfMissing();
}
