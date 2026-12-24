pipeline {
  agent { docker { image 'sayogita/jenkins-devops:v2' } }
  parameters {
    string(name: 'GCP_PROJECT_ID', defaultValue: 'project-c36e7c59-bf2d-4942-8f5', description: '')
    string(name: 'GKE_CLUSTER', defaultValue: 'gke-jenkins', description: '')
    string(name: 'GKE_LOCATION', defaultValue: 'us-central1-a', description: '')
    string(name: 'JENKINS_CIDR', defaultValue: '13.203.154.11/32', description: '')
    choice(name: 'GCP_AUTH_MODE', choices: ['WIF', 'KEY_FILE'], description: '')
    booleanParam(name: 'CREATE_IF_MISSING', defaultValue: true, description: '')
  }
  options {
    timeout(time: 30, unit: 'MINUTES')
  }
  stages {
    stage('Approve Provisioning') {
      steps {
        input message: "Ensure cluster ${params.GKE_CLUSTER} in ${params.GKE_LOCATION}?", ok: 'Proceed'
      }
    }
    stage('Ensure GKE Cluster & Authorized Networks') {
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
              export CLOUDSDK_CONFIG="${WORKSPACE}/.gcloud"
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
                gcloud auth login --cred-file="$CRED" --quiet
              else
                gcloud auth activate-service-account --key-file="$CRED" --quiet
              fi

              if gcloud container clusters describe "${GKE_CLUSTER}" \
                   --zone="${GKE_LOCATION}" \
                   --project="${GCP_PROJECT_ID}" >/dev/null 2>&1; then
                echo "Cluster ${GKE_CLUSTER} exists; merging ${JENKINS_CIDR} into authorized networks..."
                EXISTING_CIDRS=$(gcloud container clusters describe "${GKE_CLUSTER}" \
                  --zone="${GKE_LOCATION}" --project="${GCP_PROJECT_ID}" \
                  --format="value(masterAuthorizedNetworksConfig.cidrBlocks[].cidrBlock)" \
                  | tr '\\n' ',' | sed 's/,$//')
                MERGED_CIDRS=$(printf '%s,%s\\n' "$EXISTING_CIDRS" "${JENKINS_CIDR}" \
                  | tr ',' '\\n' | awk 'NF && !seen[$0]++' | paste -sd ',' -)
                gcloud container clusters update "${GKE_CLUSTER}" \
                  --zone="${GKE_LOCATION}" --project="${GCP_PROJECT_ID}" \
                  --enable-master-authorized-networks \
                  --master-authorized-networks="$MERGED_CIDRS"
              elif [ "${CREATE_IF_MISSING}" = "true" ]; then
                echo "Creating ${GKE_CLUSTER} in ${GKE_LOCATION}..."
                gcloud container clusters create "${GKE_CLUSTER}" \
                  --zone="${GKE_LOCATION}" \
                  --project="${GCP_PROJECT_ID}" \
                  --num-nodes=2 \
                  --machine-type=e2-medium \
                  --enable-master-authorized-networks \
                  --master-authorized-networks="${JENKINS_CIDR}"
              else
                echo "ERROR: ${GKE_CLUSTER} not found and CREATE_IF_MISSING=false" >&2
                exit 1
              fi
            '''
          }
        }
      }
    }
  }
}