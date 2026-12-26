#!/usr/bin/env bash
# Starts what the device test talks to: Grafana with the assistant plugin, the
# Grafana LLM app, a Prometheus and a scripted AI provider (no key needed).
#   e2e/server.sh <mock-provider.mjs> [port]
# The phone reaches it at the same address as this computer, through
#   adb reverse tcp:3000 tcp:3000
# because the LLM app calls Grafana by its public address too, from inside the container.
# The provider script is dev/mock-provider.mjs of the assistant plugin.
set -euo pipefail
mock=$1
port=${2:-3000}
PLUGIN=${PLUGIN:-1.5.1}
url=http://127.0.0.1:$port
work=$(mktemp -d)
docker network create e2e >/dev/null 2>&1 || true
docker rm -f e2e-grafana e2e-prom e2e-mock >/dev/null 2>&1 || true

cat > "$work/prometheus.yml" <<'Y'
global: { scrape_interval: 2s }
scrape_configs:
  - { job_name: prometheus, static_configs: [{ targets: ['localhost:9090'] }] }
  - { job_name: grafana, static_configs: [{ targets: ['e2e-grafana:PORT'] }] }
Y
sed -i "s/PORT/$port/" "$work/prometheus.yml"
chmod -R a+rX "$work"
docker run -d --name e2e-prom --network e2e -v "$work/prometheus.yml:/etc/prometheus/prometheus.yml:ro" prom/prometheus >/dev/null
docker run -d --name e2e-mock --network e2e -v "$(realpath "$mock"):/mock.mjs:ro" node:24-alpine node /mock.mjs 0.0.0.0 8099 >/dev/null
docker run -d --name e2e-grafana --network e2e -p "127.0.0.1:$port:$port" -e GF_SERVER_HTTP_PORT="$port" \
  -e GF_PLUGINS_PREINSTALL_SYNC="grafana-llm-app@1.3.0,grafana-assistant-app@$PLUGIN@https://github.com/hamama-smart/grafana-assistant-byok/releases/download/v$PLUGIN/grafana-assistant-app-$PLUGIN.zip" \
  -e GF_PLUGINS_ALLOW_LOADING_UNSIGNED_PLUGINS=grafana-assistant-app \
  -e GF_PLUGINS_DISABLE_PLUGINS=grafana-assistantonboarding-app \
  -e GF_SECURITY_ADMIN_PASSWORD=admin-dev -e GF_SERVER_ROOT_URL="$url/" \
  -e GF_ANALYTICS_REPORTING_ENABLED=false -e GF_ANALYTICS_CHECK_FOR_UPDATES=false -e GF_ANALYTICS_CHECK_FOR_PLUGIN_UPDATES=false \
  -e GF_AUTH_MANAGED_SERVICE_ACCOUNTS_ENABLED=true -e GF_FEATURE_TOGGLES_ENABLE=externalServiceAccounts \
  grafana/grafana:13.4.0 >/dev/null
for _ in $(seq 120); do curl -sf "$url/api/health" >/dev/null && break; sleep 1; done

api() { curl -fsS -u admin:admin-dev -H 'Content-Type: application/json' -H 'X-Disable-Provenance: true' -X "$1" "$url$2" --data-binary "$3"; }
api POST /api/plugins/grafana-llm-app/settings '{"enabled":true,"pinned":true,"jsonData":{"provider":"custom","openAI":{"url":"http://e2e-mock:8099"},"models":{"default":"base","mapping":{"base":"mock/large","large":"mock/large"}},"mcp":{"disabled":false}},"secureJsonData":{"openAIKey":"mock"}}' >/dev/null
api POST /api/plugins/grafana-assistant-app/settings '{"enabled":true,"pinned":true,"jsonData":{"providerUrl":"http://e2e-mock:8099/v1","models":[{"id":"mock/large","label":"Mock Large","reasoning":true}],"defaultModel":"mock/large","defaultEffort":"low"},"secureJsonData":{"apiKey":"mock"}}' >/dev/null
api POST /api/datasources '{"uid":"prom","name":"Prometheus","type":"prometheus","access":"proxy","url":"http://e2e-prom:9090","isDefault":true,"jsonData":{"timeInterval":"2s"}}' >/dev/null
api POST /api/folders '{"uid":"ops","title":"Ops"}' >/dev/null
panel() { printf '{"id":%s,"type":"timeseries","title":"%s","gridPos":{"x":0,"y":%s,"w":24,"h":8},"datasource":{"type":"prometheus","uid":"prom"},"targets":[{"refId":"A","expr":"%s"}]}' "$@"; }
api POST /api/dashboards/db "{\"folderUid\":\"ops\",\"overwrite\":true,\"dashboard\":{\"uid\":\"health\",\"title\":\"Server health\",\"tags\":[\"servers\"],\"time\":{\"from\":\"now-15m\",\"to\":\"now\"},\"panels\":[$(panel 1 Memory 0 process_resident_memory_bytes),$(panel 2 Goroutines 8 go_goroutines)]}}" >/dev/null
api POST /api/user/stars/dashboard/uid/health '{}' >/dev/null
api POST /api/v1/provisioning/alert-rules '{"uid":"disk","title":"Disk almost full","folderUID":"ops","ruleGroup":"disks","orgID":1,"condition":"A","for":"0s","noDataState":"OK","execErrState":"OK","annotations":{"summary":"Less than 5% left"},"data":[{"refId":"A","datasourceUid":"__expr__","relativeTimeRange":{"from":0,"to":0},"model":{"refId":"A","type":"math","expression":"1 == 1"}}]}' >/dev/null
api PUT /api/v1/provisioning/folder/ops/rule-groups/disks "$(curl -fsS -u admin:admin-dev "$url/api/v1/provisioning/folder/ops/rule-groups/disks" | python3 -c 'import json,sys; g=json.load(sys.stdin); g["interval"]=10; print(json.dumps(g))')" >/dev/null
echo "Grafana: $url (admin / admin-dev)"
