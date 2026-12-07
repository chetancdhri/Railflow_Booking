#!/usr/bin/env python3
"""Regenerates the Kubernetes PrometheusRule and dashboard ConfigMap source from the docker-compose copies."""
import shutil, yaml, pathlib
root = pathlib.Path(__file__).resolve().parent.parent
alerts = yaml.safe_load((root / "infra/docker/alerts.yml").read_text())
rule = {"apiVersion": "monitoring.coreos.com/v1", "kind": "PrometheusRule",
        "metadata": {"name": "railflow-alerts", "labels": {"release": "kube-prometheus-stack"}},
        "spec": {"groups": alerts["groups"]}}
out = root / "infra/k8s/components/monitoring"
(out / "prometheus-rule.yaml").write_text(
    "# GENERATED from infra/docker/alerts.yml - edit that file, then run scripts/gen-prometheus-rule.py\n"
    + yaml.safe_dump(rule, sort_keys=False, width=140))
shutil.copy(root / "infra/docker/grafana/dashboards/railflow-overview.json", out / "railflow-overview.json")
print("updated", out)
