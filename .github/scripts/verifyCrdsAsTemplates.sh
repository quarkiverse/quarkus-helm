#!/usr/bin/env bash
# Verifies in a Kubernetes cluster that the CRDs emitted as chart templates (quarkus.helm.crds.mode=templates)
# are installed, updated by "helm upgrade", and kept by "helm uninstall".
#
# usage (from the root of the repository, after "mvn install -DskipTests"):
# ./.github/scripts/verifyCrdsAsTemplates.sh <namespace>
set -euo pipefail

K8S_NAMESPACE="${1:-helmcrds}"
RELEASE=crds
CHART_NAME=my-chart-with-crds
CRD=crontabs.stable.example.com
# CRD that is added in the same file as a second YAML document when upgrading the chart
SECOND_CRD=backups.stable.example.com
NEW_FIELD_TYPE='{.spec.versions[0].schema.openAPIV3Schema.properties.spec.properties.suspend.type}'
RESOURCE_POLICY='{.metadata.annotations.helm\.sh/resource-policy}'

cd "$(dirname "$0")/../../integration-tests/helm-kubernetes-with-crds"
CHART="target/helm/kubernetes/$CHART_NAME"
INPUT_DIR="$(mktemp -d)"

cleanup() {
  rm -rf "$INPUT_DIR"
  helm uninstall "$RELEASE" -n "$K8S_NAMESPACE" --ignore-not-found || true
  helm uninstall "$RELEASE-2" -n "$K8S_NAMESPACE-2" --ignore-not-found || true
  kubectl delete crd "$CRD" "$SECOND_CRD" --ignore-not-found
  kubectl delete namespace "$K8S_NAMESPACE" "$K8S_NAMESPACE-2" --ignore-not-found
}
trap cleanup EXIT

# Builds the chart: the first argument is the input directory, the rest are extra Maven arguments
buildChart() {
  local inputDir="$1"
  shift
  mvn -q clean package -DskipTests -Dquarkus.helm.input-directory="$inputDir" "$@"
}

# Adds the Helm ownership metadata, so the release can adopt a CRD that was not created by it
adoptCrd() {
  kubectl label crd "$CRD" app.kubernetes.io/managed-by=Helm --overwrite
  kubectl annotate crd "$CRD" "meta.helm.sh/release-name=$RELEASE" "meta.helm.sh/release-namespace=$K8S_NAMESPACE" \
    --overwrite
}

# Removes the release and the CRDs, so the next scenario starts from scratch
reset() {
  helm uninstall "$RELEASE" -n "$K8S_NAMESPACE" --ignore-not-found
  kubectl delete crd "$CRD" "$SECOND_CRD" --ignore-not-found
}

assertFails() {
  local description="$1" expected="$2" output
  shift 2
  if output="$("$@" 2>&1)"; then
    echo "FAILED: $description. The command should have failed: $*" >&2
    exit 1
  fi
  if [[ "$output" != *"$expected"* ]]; then
    echo "FAILED: $description. Expected an error with '$expected', but was: $output" >&2
    exit 1
  fi
  echo "OK: $description"
}

# Counts the CRDs that "helm template" renders using the given options
renderedCrds() {
  helm template "$RELEASE" "$CHART" "$@" | grep -c '^kind: CustomResourceDefinition$' || true
}

assertEquals() {
  if [[ "$2" != "$3" ]]; then
    echo "FAILED: $1. Expected '$2', but was '$3'" >&2
    exit 1
  fi
  echo "OK: $1"
}

echo "=== helm install creates the CRDs with the keep policy"
mvn -q clean package -DskipTests
helm lint "$CHART"
assertEquals "the CRDs are rendered by default" "1" "$(renderedCrds)"
assertEquals "the CRDs are not rendered when app.crds.install is false" "0" "$(renderedCrds --set app.crds.install=false)"
assertEquals "the CRDs are rendered when app.crds.install is removed" "1" "$(renderedCrds --set app.crds.install=null)"
assertEquals "the CRDs are rendered when app.crds is removed" "1" "$(renderedCrds --set app.crds=null)"
helm install "$RELEASE" "$CHART" -n "$K8S_NAMESPACE" --create-namespace --set app.replicas=0 > /dev/null
kubectl wait --for=condition=Established "crd/$CRD" --timeout=60s
assertEquals "the CRD has the keep policy" "keep" "$(kubectl get crd "$CRD" -o jsonpath="$RESOURCE_POLICY")"
assertEquals "the CRD does not have the new field yet" "" "$(kubectl get crd "$CRD" -o jsonpath="$NEW_FIELD_TYPE")"

echo "=== helm upgrade updates the schema of the CRDs"
cp -r src/main/helm/. "$INPUT_DIR"
sed -i 's/^\( *\)replicas:$/\1suspend:\n\1  type: boolean\n\1replicas:/' "$INPUT_DIR/crds/$CRD.yaml"
# a second CRD in the same file (after a document with only comments), and a file that is not a YAML file
{
  printf -- '---\n# only a comment\n---\n'
  sed 's/crontab/backup/g; s/CronTab/Backup/g; s/- ct$/- bk/' "src/main/helm/crds/$CRD.yaml"
} >> "$INPUT_DIR/crds/$CRD.yaml"
echo 'not: [a YAML file' > "$INPUT_DIR/crds/notes.txt"
buildChart "$INPUT_DIR"
helm lint "$CHART"
helm upgrade "$RELEASE" "$CHART" -n "$K8S_NAMESPACE" --set app.replicas=0 > /dev/null
assertEquals "the CRD has the new field" "boolean" "$(kubectl get crd "$CRD" -o jsonpath="$NEW_FIELD_TYPE")"
assertEquals "the second CRD of the file was installed" "$SECOND_CRD" \
  "$(kubectl get crd "$SECOND_CRD" -o jsonpath='{.metadata.name}')"

echo "=== a second release needs app.crds.install=false"
if helm install "$RELEASE-2" "$CHART" -n "$K8S_NAMESPACE-2" --create-namespace --set app.replicas=0; then
  echo "FAILED: a second release should not be able to own the CRDs" >&2
  exit 1
fi
helm uninstall "$RELEASE-2" -n "$K8S_NAMESPACE-2" --ignore-not-found
helm install "$RELEASE-2" "$CHART" -n "$K8S_NAMESPACE-2" --create-namespace --set app.replicas=0 \
  --set app.crds.install=false > /dev/null
echo "OK: the second release was installed without the CRDs"

echo "=== helm uninstall keeps the CRDs"
helm uninstall "$RELEASE" -n "$K8S_NAMESPACE"
assertEquals "the CRD still exists" "$CRD" "$(kubectl get crd "$CRD" -o jsonpath='{.metadata.name}')"

echo "=== helm install adopts the CRDs that were kept"
helm install "$RELEASE" "$CHART" -n "$K8S_NAMESPACE" --set app.replicas=0 > /dev/null
assertEquals "the CRD still has the new field" "boolean" "$(kubectl get crd "$CRD" -o jsonpath="$NEW_FIELD_TYPE")"

echo "=== migration: CRDs installed by a previous chart using the crds directory"
reset
buildChart src/main/helm -Dquarkus.helm.crds.mode=crds-directory
helm install "$RELEASE" "$CHART" -n "$K8S_NAMESPACE" --set app.replicas=0 > /dev/null
assertEquals "the CRD of the crds directory does not have the keep policy" "" \
  "$(kubectl get crd "$CRD" -o jsonpath="$RESOURCE_POLICY")"
buildChart "$INPUT_DIR"
assertFails "the upgrade fails until the CRD has the Helm ownership metadata" "invalid ownership metadata" \
  helm upgrade "$RELEASE" "$CHART" -n "$K8S_NAMESPACE" --set app.replicas=0
adoptCrd
helm upgrade "$RELEASE" "$CHART" -n "$K8S_NAMESPACE" --set app.replicas=0 > /dev/null
assertEquals "the adopted CRD has the keep policy" "keep" "$(kubectl get crd "$CRD" -o jsonpath="$RESOURCE_POLICY")"
assertEquals "the adopted CRD has the new field" "boolean" "$(kubectl get crd "$CRD" -o jsonpath="$NEW_FIELD_TYPE")"

echo "=== migration: CRDs applied using kubectl apply"
reset
kubectl apply -f "src/main/helm/crds/$CRD.yaml"
assertFails "the install fails until the CRD has the Helm ownership metadata" "invalid ownership metadata" \
  helm install "$RELEASE" "$CHART" -n "$K8S_NAMESPACE" --set app.replicas=0
helm uninstall "$RELEASE" -n "$K8S_NAMESPACE" --ignore-not-found
adoptCrd
# Helm 4 uses server-side apply, so it conflicts with the fields owned by "kubectl-client-side-apply": it needs
# "--force-conflicts" once. Helm 3 does not have this option, and it does not need it.
if [[ "$(helm version --template '{{.Version}}')" == v3.* ]]; then
  helm install "$RELEASE" "$CHART" -n "$K8S_NAMESPACE" --set app.replicas=0 > /dev/null
else
  assertFails "Helm conflicts with kubectl when the CRD is different" "kubectl-client-side-apply" \
    helm install "$RELEASE" "$CHART" -n "$K8S_NAMESPACE" --set app.replicas=0
  helm uninstall "$RELEASE" -n "$K8S_NAMESPACE" --ignore-not-found
  helm install "$RELEASE" "$CHART" -n "$K8S_NAMESPACE" --set app.replicas=0 --force-conflicts > /dev/null
  # once Helm owns the fields, the next upgrades don't need the option
  helm upgrade "$RELEASE" "$CHART" -n "$K8S_NAMESPACE" --set app.replicas=0 > /dev/null
fi
assertEquals "the CRD applied using kubectl has the new field" "boolean" \
  "$(kubectl get crd "$CRD" -o jsonpath="$NEW_FIELD_TYPE")"

echo "All the verifications passed"
