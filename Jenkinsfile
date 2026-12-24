pipeline {
  agent any

  options {
    disableConcurrentBuilds()
    timestamps()
    timeout(time: 30, unit: 'MINUTES')
  }

  environment {
    REGISTRY_HOST   = 'docker.io'
    IMAGE_NAME      = 'python-app'
    GCP_PROJECT_ID  = 'project-c36e7c59-bf2d-4942-8f5'
    GCP_SA_EMAIL    = 'jenkins-gke-deployer@project-c36e7c59-bf2d-4942-8f5.iam.gserviceaccount.com'
    GKE_CLUSTER     = 'gke-jenkins'
    GKE_LOCATION    = 'us-central1-a'
    GKE_NAMESPACE   = 'jenkins-deploy'
    GKE_DEPLOYMENT  = 'python-app'
    K8S_MANIFEST    = 'k8s/deployment.yaml'
    AUTH_DIR        = '/var/jenkins_home/workspace/GKE-connection/.gke_auth'
  }

  stages {
    stage('Checkout') {
      steps {
        git branch: 'main', url: 'https://github.com/sayogitasahoo2/docker.git'
      }
    }

    stage('Build & Push Python Image') {
      steps {
        script {
          env.GIT_SHORT_SHA = sh(script: 'git rev-parse --short HEAD', returnStdout: true).trim()
          env.IMAGE_TAG     = "${env.BUILD_NUMBER}-${env.GIT_SHORT_SHA}"
        }
        withCredentials([
          usernamePassword(
            credentialsId: 'dockerhub-creds',
            usernameVariable: 'REG_USER',
            passwordVariable: 'REG_PASS'
          )
        ]) {
          sh '''#!/usr/bin/env bash
            set -euo pipefail
            echo "$REG_PASS" | docker login "$REGISTRY_HOST" -u "$REG_USER" --password-stdin
            FULL_IMAGE="${REGISTRY_HOST}/${REG_USER}/${IMAGE_NAME}:${IMAGE_TAG}"
            docker build --pull -t "$FULL_IMAGE" .
            docker push "$FULL_IMAGE"
          '''
        }
      }
    }

    stage('Deploy Python App to GKE') {
      steps {
        withCredentials([
          usernamePassword(
            credentialsId: 'dockerhub-creds',
            usernameVariable: 'REG_USER',
            passwordVariable: 'REG_PASS'
          ),
          file(credentialsId: 'gke-kubeconfig', variable: 'BASE_KUBECONFIG'),
          file(credentialsId: 'jenkins-wif-creds', variable: 'WIF_CREDS'),
          string(credentialsId: 'jenkins-oidc-token', variable: 'OIDC_JWT')
        ]) {
          sh '''#!/usr/bin/env bash
            set -euo pipefail
            export PATH="$PATH:/usr/lib/google-cloud-sdk/bin:/opt/google-cloud-sdk/bin"

            mkdir -p "$AUTH_DIR"
            chmod 700 "$AUTH_DIR"

            # Always clean up staged auth files on exit (success or failure)
            cleanup_auth() {
              rm -rf "$AUTH_DIR" "${WORKSPACE}/.gcloud_deploy" || true
            }
            trap cleanup_auth EXIT

            # 1. Stage OIDC JWT at the exact path referenced by wif-creds.json
            OIDC_JWT_PATH="${AUTH_DIR}/oidc.jwt"
            printf '%s' "$OIDC_JWT" > "$OIDC_JWT_PATH"
            chmod 600 "$OIDC_JWT_PATH"

            # 2. Inline JWT structure, header, claim & expiry check (no token value logged)
            python3 - <<'PY'
import base64, json, pathlib, time

jwt_path = pathlib.Path("/var/jenkins_home/workspace/GKE-connection/.gke_auth/oidc.jwt")
raw = jwt_path.read_text().strip()
parts = raw.split(".")
print(f"JWT parts: {len(parts)}, length: {len(raw)}")
if len(parts) != 3:
    raise SystemExit("ERROR: oidc.jwt is not a 3-part JWT (header.payload.signature).")

def decode_segment(seg: str) -> dict:
    seg += "=" * (-len(seg) % 4)
    return json.loads(base64.urlsafe_b64decode(seg.encode("utf-8")).decode("utf-8"))

header = decode_segment(parts[0])
payload = decode_segment(parts[1])
now = int(time.time())
exp = payload.get("exp")

print("JWT header:", {"alg": header.get("alg"), "typ": header.get("typ"), "kid": header.get("kid")})
print("JWT claims:", {
    "iss": payload.get("iss"),
    "aud": payload.get("aud"),
    "sub": payload.get("sub"),
    "iat": payload.get("iat"),
    "exp": exp,
    "expired": (exp is not None and exp <= now),
})
if exp is not None and exp <= now:
    raise SystemExit("ERROR: oidc.jwt is already expired.")
PY

            # 3. Stage WIF external_account credential config and configure gcloud/ADC
            WIF_JSON_PATH="${AUTH_DIR}/wif-creds.json"
            cp "$WIF_CREDS" "$WIF_JSON_PATH"
            chmod 600 "$WIF_JSON_PATH"

            export CLOUDSDK_CONFIG="${AUTH_DIR}/gcloud_cfg"
            export CLOUDSDK_CORE_PROJECT="$GCP_PROJECT_ID"
            export CLOUDSDK_CORE_DISABLE_PROMPTS=1
            export GOOGLE_APPLICATION_CREDENTIALS="$WIF_JSON_PATH"
            export CLOUDSDK_AUTH_CREDENTIAL_FILE_OVERRIDE="$WIF_JSON_PATH"
            mkdir -p "$CLOUDSDK_CONFIG"
            chmod 700 "$CLOUDSDK_CONFIG"

            # Verify ADC / WIF token exchange can mint a GCP access token
            GCP_ACCESS_TOKEN=$(gcloud auth application-default print-access-token)

            # 4. Build standalone bearer-token kubeconfig from BASE_KUBECONFIG
            export KUBECONFIG="${AUTH_DIR}/kubeconfig"
            cp "$BASE_KUBECONFIG" "${AUTH_DIR}/base_kubeconfig"
            chmod 600 "${AUTH_DIR}/base_kubeconfig" "$KUBECONFIG"

            CONTEXT_NAME=$(KUBECONFIG="${AUTH_DIR}/base_kubeconfig" kubectl config current-context)
            CLUSTER_NAME=$(KUBECONFIG="${AUTH_DIR}/base_kubeconfig" kubectl config view -o jsonpath="{.contexts[?(@.name==\"${CONTEXT_NAME}\")].context.cluster}")
            SERVER_URL=$(KUBECONFIG="${AUTH_DIR}/base_kubeconfig" kubectl config view -o jsonpath="{.clusters[?(@.name==\"${CLUSTER_NAME}\")].cluster.server}")
            CA_DATA=$(KUBECONFIG="${AUTH_DIR}/base_kubeconfig" kubectl config view --raw -o jsonpath="{.clusters[?(@.name==\"${CLUSTER_NAME}\")].cluster.certificate-authority-data}")

            cat > "$KUBECONFIG" <<EOF
apiVersion: v1
kind: Config
current-context: gke-wif-deploy
clusters:
- name: gke-jenkins
  cluster:
    server: ${SERVER_URL}
    certificate-authority-data: ${CA_DATA}
contexts:
- name: gke-wif-deploy
  context:
    cluster: gke-jenkins
    user: wif-deployer
users:
- name: wif-deployer
  user:
    token: ${GCP_ACCESS_TOKEN}
EOF
            chmod 600 "$KUBECONFIG"

            # 5. Deploy to GKE
            kubectl create namespace "$GKE_NAMESPACE" --dry-run=client -o yaml | kubectl apply -f -
            kubectl apply -f "$K8S_MANIFEST" -n "$GKE_NAMESPACE"

            FULL_IMAGE="${REGISTRY_HOST}/${REG_USER}/${IMAGE_NAME}:${IMAGE_TAG}"
            kubectl set image "deployment/${GKE_DEPLOYMENT}" \
              "${GKE_DEPLOYMENT}=${FULL_IMAGE}" \
              -n "$GKE_NAMESPACE"

            kubectl rollout status "deployment/${GKE_DEPLOYMENT}" \
              -n "$GKE_NAMESPACE" \
              --timeout=180s

            kubectl get pods,svc,ingress -n "$GKE_NAMESPACE"
          '''
        }
      }
    }
  }

  post {
    always {
      sh '''#!/usr/bin/env bash
        docker logout "$REGISTRY_HOST" >/dev/null 2>&1 || true
        rm -rf /var/jenkins_home/workspace/GKE-connection/.gke_auth .gke_auth .gcloud_deploy || true
      '''
    }
  }
}