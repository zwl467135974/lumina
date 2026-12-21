{{/*
Lumina 辅助模板
*/}}

{{- define "lumina.fullname" -}}
{{- .Release.Name -}}
{{- end -}}

{{- define "lumina.labels" -}}
app.kubernetes.io/name: lumina
app.kubernetes.io/instance: {{ .Release.Name }}
helm.sh/chart: {{ .Chart.Name }}-{{ .Chart.Version }}
{{- end -}}

{{- define "lumina.image" -}}
{{- .registry }}/{{ .namespace }}/{{ .name }}:{{ .tag | default .globalTag -}}
{{- end -}}

{{/*
网关信任令牌（网关与各业务服务共用）：显式配置的 secrets.gatewayToken 优先；
否则沿用集群里已有的 Secret（upgrade 不会让令牌变化）；首次安装时生成 48 位随机令牌。
lookup 在 helm template / helm lint（没有集群连接）时返回空，于是走生成分支。
*/}}
{{- define "lumina.gatewayToken" -}}
{{- $token := .Values.secrets.gatewayToken | default "" -}}
{{- if eq $token "" -}}
{{- $existing := lookup "v1" "Secret" .Release.Namespace (printf "%s-secret" (include "lumina.fullname" .)) -}}
{{- if $existing -}}
{{- $token = index $existing.data "LUMINA_GATEWAY_TOKEN" | default "" | b64dec -}}
{{- end -}}
{{- if eq $token "" -}}
{{- $token = randAlphaNum 48 -}}
{{- end -}}
{{- end -}}
{{- $token -}}
{{- end -}}
