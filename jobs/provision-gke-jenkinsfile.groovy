pipeline {
  agent none

  options {
    disableConcurrentBuilds()
    timeout(time: 30, unit: 'MINUTES')
  }

  environment {
    GCP_PROJECT_ID = 'project-c36e7c59-bf2d-4942-8f5'
    GKE_CLUSTER    = 'gke-jenkins'
    GKE_LOCATION   = 'us-central1-a'
    JENKINS_CIDR   = '13.203.154.11/32'
  }

  stages {
    stage('Approve Provisioning') {
      steps {
        input(
          message: "Ensure cluster ${env.GKE_CLUSTER} in ${env.GKE_LOCATION} (${env.GCP_PROJECT_ID})?",
          ok: 'Proceed'
        )
      }
    }

    stage('Ensure GKE Cluster & Authorized Networks') {
      agent {
        docker {
          image 'sayogita/jenkins-devops:v2'
          reuseNode true
        }
      }
      steps {
        script {
          withCredentials([string(credentialsId: 'jenkins-oidc-token', variable: 'OIDC_JWT')]) {
            sh '''
              set -euo pipefail

              TOKEN_DIR="${WORKSPACE}/.gcloud_provision"
              mkdir -p "$TOKEN_DIR"
              chmod 700 "$TOKEN_DIR"

              # Save token inside workspace instead of /var/run/secrets (UID 1000 writable)
              printf '%s' "$OIDC_JWT" > "${TOKEN_DIR}/oidc_token"
              chmod 600 "${TOKEN_DIR}/oidc_token"

              # Export for gcloud commands using this access token directly
              export CLOUDSDK_AUTH_ACCESS_TOKEN="$(cat "${TOKEN_DIR}/oidc_token")"

              if gcloud container clusters describe "$GKE_CLUSTER" \
                   --zone="$GKE_LOCATION" \
                   --project="$GCP_PROJECT_ID" >/dev/null 2>&1; then
                echo "Cluster $GKE_CLUSTER already exists in $GKE_LOCATION."

                EXISTING_CIDRS=$(gcloud container clusters describe "$GKE_CLUSTER" \
                  --zone="$GKE_LOCATION" \
                  --project="$GCP_PROJECT_ID" \
                  --format="value(masterAuthorizedNetworksConfig.cidrBlocks[].cidrBlock)" \
                  | tr '\n' ',' | sed 's/,$//')

                MERGED_CIDRS=$(printf '%s,%s\n' "$EXISTING_CIDRS" "$JENKINS_CIDR" \
                  | tr ',' '\n' | awk 'NF && !seen[$0]++' | paste -sd ',' -)

                echo "Updating master authorized networks: $MERGED_CIDRS"
                gcloud container clusters update "$GKE_CLUSTER" \
                  --zone="$GKE_LOCATION" \
                  --project="$GCP_PROJECT_ID" \
                  --enable-master-authorized-networks \
                  --master-authorized-networks="$MERGED_CIDRS"
              else
                echo "Creating cluster $GKE_CLUSTER in $GKE_LOCATION..."
                gcloud container clusters create "$GKE_CLUSTER" \
                  --zone="$GKE_LOCATION" \
                  --project="$GCP_PROJECT_ID" \
                  --num-nodes=2 \
                  --machine-type=e2-medium \
                  --enable-master-authorized-networks \
                  --master-authorized-networks="$JENKINS_CIDR"
              fi

              gcloud container clusters describe "$GKE_CLUSTER" \
                --zone="$GKE_LOCATION" \
                --project="$GCP_PROJECT_ID" \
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