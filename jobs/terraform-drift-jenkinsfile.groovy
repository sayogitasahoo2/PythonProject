pipeline {
  agent { docker { image 'hashicorp/terraform:1.9'; args '--entrypoint=""' } }
  triggers { cron('0 2 * * *') }
  environment { TF_DIR = 'infra/cloud-armor'; SLACK_CRED_ID = 'slack-webhook-url' }
  stages {
    stage('Drift Check') {
      steps {
        script {
          def rc = sh(script: """
            set -u
            cd "${env.TF_DIR}"
            terraform init -input=false >/dev/null
            terraform plan -detailed-exitcode -no-color -var-file=terraform.tfvars -out=drift.tfplan > plan.txt 2>&1
            echo \$?
          """, returnStdout: true).trim()
          env.DRIFT_RC = rc
          if (rc == '2') { unstable('Cloud Armor drift detected') }
          else if (rc != '0') { error("terraform plan failed: ${rc}") }
        }
      }
    }
  }
  post {
    always {
      script {
        if ((env.DRIFT_RC ?: '1') != '0') {
          withCredentials([string(credentialsId: "${env.SLACK_CRED_ID}", variable: 'WEBHOOK')]) {
            sh 'curl -sf -X POST -H "Content-type: application/json" --data "{\\"text\\":\\"Cloud Armor drift/error (rc=${DRIFT_RC}) on project-c36e7c59-bf2d-4942-8f5: ${BUILD_URL}console\\"}" "$WEBHOOK" >/dev/null'
          }
        }
      }
    }
  }
}