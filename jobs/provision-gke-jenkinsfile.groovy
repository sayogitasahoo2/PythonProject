pipeline {
  agent none
  parameters {
    string(name: 'GCP_PROJECT_ID', defaultValue: 'project-c36e7c59-bf2d-4942-8f5', description: 'Target GCP project ID')
    string(name: 'GKE_CLUSTER', defaultValue: 'gke-jenkins', description: 'Target GKE cluster name')
    string(name: 'GKE_LOCATION', defaultValue: 'us-central1-a', description: 'GKE zone or region')
    string(name: 'JENKINS_CIDR', defaultValue: '13.203.154.11/32', description: 'Jenkins controller CIDR to allowlist')
    choice(name: 'GCP_AUTH_MODE', choices: ['WIF', 'KEY_FILE'], description: 'Authentication mode for gcloud')
    booleanParam(name: 'CREATE_IF_MISSING', defaultValue: true, description: 'Create cluster if it does not exist')
  }
  options {
    timeout(time: 30, unit: 'MINUTES')
    disableConcurrentBuilds()
  }
  environment {
    JENKINS_IMAGE = 'sayogita/jenkins-devops:v2'
  }
  stages {
    stage('Approve Provisioning') {
      steps {
        input message: "Ensure cluster ${params.GKE_CLUSTER} in ${params.GKE_LOCATION} (${params.GCP_PROJECT_ID})?", ok: 'Proceed'
      }
    }

    stage('Ensure GKE Cluster & Authorized Networks') {
      agent {
        docker {
          image "${env.JENKINS_IMAGE}"
          args '--entrypoint=""'
        }
      }
      steps {
        script {
          def gcpCredId = (params.GCP_AUTH_MODE == 'WIF') ? 'jenkins-wif-creds' : 'gcp-sa-key'
          def bindings = [file(credentialsId: gcpCredId, variable: 'CRED')]
          if (params.GCP_AUTH_MODE == 'WIF') {
            bindings << string(credentialsId: 'jenkins-oidc-token', variable: 'OIDC_JWT')
          }

          withCredentials(bindings) {
            sh '''
              set -euo pipefail
              set +x

              export CLOUDSDK_CONFIG="${WORKSPACE}/.gcloud_provision"
              mkdir -p "$CLOUDSDK_CONFIG"
              chmod 700 "$CLOUDSDK_CONFIG"

              OIDC_TOKEN_PATH="/var/run/secrets/oidc/token"
              CREATED_TOKEN_FILE="false"

              cleanup() {
                set +e
                if [ "${CREATED_TOKEN_FILE}" = "true" ] && [ -f "${OIDC_TOKEN_PATH}" ]; then
                  shred -u "${OIDC_TOKEN_PATH}" 2>/dev/null || rm -f "${OIDC_TOKEN_PATH}"
                fi
                rm -rf "$CLOUDSDK_CONFIG"
              }
              trap cleanup EXIT

              if [ "${GCP_AUTH_MODE}" = "WIF" ]; then
                if [ -n "${OIDC_JWT:-}" ]; then
                  umask 077
                  mkdir -p "$(dirname "$OIDC_TOKEN_PATH")"
                  printf '%s' "$OIDC_JWT" > "$OIDC_TOKEN_PATH"
                  chmod 600 "$OIDC_TOKEN_PATH"
                  CREATED_TOKEN_FILE="true"
                fi

                test -s "$CRED"
                test -s "$OIDC_TOKEN_PATH"

                TOKEN_VAL=$(tr -d '[:space:]' < "$OIDC_TOKEN_PATH")
                printf '%s' "$TOKEN_VAL" > "$OIDC_TOKEN_PATH"
                echo "$TOKEN_VAL" | grep -Eq '^[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+$'

                if command -v jq >/dev/null 2>&1; then
                  CFG_SRC=$(jq -r '.credential_source.file // empty' "$CRED")
                  if [ -n "$CFG_SRC" ] && [ "$CFG_SRC" != "$OIDC_TOKEN_PATH" ]; then
                    echo "ERROR: cred-config expects token at $CFG_SRC, found $OIDC_TOKEN_PATH" >&2
                    exit 1
                  fi
                fi

                gcloud auth login --cred-file="$CRED" --quiet
              else
                test -s "$CRED"
                gcloud auth activate-service-account --key-file="$CRED" --quiet
              fi

              gcloud config set project "${GCP_PROJECT_ID}" --quiet

              if gcloud container clusters describe "${GKE_CLUSTER}" \
                   --zone="${GKE_LOCATION}" \
                   --project="${GCP_PROJECT_ID}" >/dev/null 2>&1; then
                echo "Cluster ${GKE_CLUSTER} already exists."
                if [ -n "${JENKINS_CIDR}" ]; then
                  EXISTING_CIDRS=$(gcloud container clusters describe "${GKE_CLUSTER}" \
                    --zone="${GKE_LOCATION}" \
                    --project="${GCP_PROJECT_ID}" \
                    --format="value(masterAuthorizedNetworksConfig.cidrBlocks[].cidrBlock)" \
                    | tr '\\n' ',' | sed 's/,$//')

                  MERGED_CIDRS=$(printf '%s,%s\\n' "$EXISTING_CIDRS" "${JENKINS_CIDR}" \
                    | tr ',' '\\n' | awk 'NF && !seen[$0]++' | paste -sd ',' -)

                  echo "Updating master authorized networks: ${MERGED_CIDRS}"
                  gcloud container clusters update "${GKE_CLUSTER}" \
                    --zone="${GKE_LOCATION}" \
                    --project="${GCP_PROJECT_ID}" \
                    --enable-master-authorized-networks \
                    --master-authorized-networks="$MERGED_CIDRS"
                fi
              elif [ "${CREATE_IF_MISSING}" = "true" ]; then
                echo "Creating cluster ${GKE_CLUSTER} in ${GKE_LOCATION}..."
                gcloud container clusters create "${GKE_CLUSTER}" \
                  --zone="${GKE_LOCATION}" \
                  --project="${GCP_PROJECT_ID}" \
                  --num-nodes=2 \
                  --machine-type=e2-medium \
                  --enable-master-authorized-networks \
                  --master-authorized-networks="${JENKINS_CIDR}"
              else
                echo "ERROR: Cluster ${GKE_CLUSTER} not found and CREATE_IF_MISSING=false" >&2
                exit 1
              fi

              gcloud container clusters describe "${GKE_CLUSTER}" \
                --zone="${GKE_LOCATION}" \
                --project="${GCP_PROJECT_ID}" \
                --format="table(name,status,endpoint,masterAuthorizedNetworksConfig.enabled,masterAuthorizedNetworksConfig.cidrBlocks[].cidrBlock)"
            '''
          }
        }
      }
    }
  }
  post {
    always {
      node('built-in') {
        sh 'rm -rf .gcloud_provision || true'
      }
    }
  }
}