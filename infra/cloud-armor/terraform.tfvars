project_id           = "project-c36e7c59-bf2d-4942-8f5"
policy_name          = "python-app-armor-policy"
waf_preview          = true
blocked_cidrs        = ["203.0.113.0/24"]
callback_allow_ip    = "198.51.100.10/32"
excluded_path_prefix = "/webhooks/stripe"
xss_opt_out_rule_ids = ["owasp-crs-v042200-id941150-xss"]