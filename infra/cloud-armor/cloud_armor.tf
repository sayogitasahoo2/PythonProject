variable "project_id"           { type = string }
variable "policy_name"          { type = string; default = "python-app-armor-policy" }
variable "waf_preview"          { type = bool; default = true }
variable "blocked_cidrs"        { type = list(string); default = ["203.0.113.0/24"] }
variable "callback_allow_ip"    { type = string; default = "198.51.100.10/32" }
variable "excluded_path_prefix" { type = string; default = "/webhooks/stripe" }
variable "xss_opt_out_rule_ids" { type = list(string); default = ["owasp-crs-v042200-id941150-xss"] }

resource "google_compute_security_policy" "python_app" {
  project     = var.project_id
  name        = var.policy_name
  description = "WAF, rate limiting, and tuned exclusions for python-app"

  adaptive_protection_config {
    layer_7_ddos_defense_config { enable = true }
  }

  rule {
    action   = "allow"
    priority = "2147483647"
    match { versioned_expr = "SRC_IPS_V1"; config { src_ip_ranges = ["*"] } }
  }
}

resource "google_compute_security_policy_rule" "block_cidrs" {
  project         = var.project_id
  security_policy = google_compute_security_policy.python_app.name
  priority        = 1000
  action          = "deny(403)"
  preview         = false
  match { versioned_expr = "SRC_IPS_V1"; config { src_ip_ranges = var.blocked_cidrs } }
}

resource "google_compute_security_policy_rule" "xss_waf_preview" {
  project         = var.project_id
  security_policy = google_compute_security_policy.python_app.name
  priority        = 1050
  action          = "deny(403)"
  preview         = var.waf_preview
  match {
    expr {
      expression = join(" && ", [
        "evaluatePreconfiguredWaf('xss-v422-stable', {'sensitivity': 2, 'opt_out_rule_ids': [${join(", ", [for id in var.xss_opt_out_rule_ids : "'${id}'"])}]})",
        "!request.path.lower().urlDecode().startsWith('${var.excluded_path_prefix}')",
        "!inIpRange(origin.ip, '${var.callback_allow_ip}')"
      ])
    }
  }
}

resource "google_compute_security_policy_rule" "callback_ip_allow" {
  project         = var.project_id
  security_policy = google_compute_security_policy.python_app.name
  priority        = 1500
  action          = "allow"
  preview         = false
  match { expr { expression = "inIpRange(origin.ip, '${var.callback_allow_ip}') && request.path == '/api/callback'" } }
}

resource "google_compute_security_policy_rule" "rate_limit" {
  project         = var.project_id
  security_policy = google_compute_security_policy.python_app.name
  priority        = 2000
  action          = "rate_based_ban"
  preview         = false
  match { versioned_expr = "SRC_IPS_V1"; config { src_ip_ranges = ["*"] } }
  rate_limit_options {
    conform_action = "allow"
    exceed_action  = "deny(429)"
    enforce_on_key = "IP"
    ban_duration_sec = 300
    rate_limit_threshold { count = 100; interval_sec = 60 }
  }
}