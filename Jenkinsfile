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
    GCP_PROJECT_NUM = '829831148343'
    WIF_POOL_ID     = 'github-pool'
    WIF_PROVIDER_ID = 'github-oidc'
    GCP_SA_EMAIL    = 'jenkins-gke-deployer@project-c36e7c59-bf2d-4942-8f5.iam.gserviceaccount.com'
    GKE_CLUSTER     = 'gke-jenkins'
    GKE_LOCATION    = 'us-central1-a'
    GKE_NAMESPACE   = 'jenkins-deploy'
    GKE_DEPLOYMENT  = 'python-app'
    K8S_MANIFEST    = 'k8s/deployment.yaml'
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
          sh '''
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
          string(credentialsId: 'jenkins-oidc-token', variable: 'OIDC_JWT')
        ]) {
          sh '''
            set -euo pipefail
            export PATH="$PATH:/usr/lib/google-cloud-sdk/bin:/opt/google-cloud-sdk/bin"

            WORK_AUTH="${WORKSPACE}/.gke_auth"
            mkdir -p "$WORK_AUTH"
            chmod 700 "$WORK_AUTH"

            # Sanity-check JWT structure without printing the token
            JWT_SEGMENTS=$(awk -F'.' '{print NF}' <<< "$OIDC_JWT")
            echo "OIDC JWT segments: ${JWT_SEGMENTS}"
            if [ "$JWT_SEGMENTS" -ne 3 ]; then
              echo "ERROR: jenkins-oidc-token is not a 3-part JWT."
              exit 1
            fi

            # 1. Exchange OIDC JWT for a GCP STS token (keyless WIF) with full error output
            AUDIENCE="//iam.googleapis.com/projects/${GCP_PROJECT_NUM}/locations/global/workloadIdentityPools/${WIF_POOL_ID}/providers/${WIF_PROVIDER_ID}"
            STS_HTTP=$(curl -sS -o "${WORK_AUTH}/sts_resp.json" -w "%{http_code}" \
              -X POST "https://sts.googleapis.com/v1/token" \
              -H "Content-Type: application/json" \
              -d "{
                \"grantType\": \"urn:ietf:params:oauth:grant-type:token-exchange\",
                \"audience\": \"${AUDIENCE}\",
                \"scope\": \"https://www.googleapis.com/auth/cloud-platform\",
                \"requestedTokenType\": \"urn:ietf:params:oauth:token-type:access_token\",
                \"subjectToken\": \"${OIDC_JWT}\",
                \"subjectTokenType\": \"urn:ietf:params:oauth:token-type:jwt\"
              }")

            echo "STS HTTP status: ${STS_HTTP}"
            if [ "$STS_HTTP" -lt 200 ] \vert{}\vert{} [ "$STS_HTTP" -ge 300 ]; then
              echo "STS error body:"
              cat "${WORK_AUTH}/sts_resp.json"
              exit 1
            fi

            STS_TOKEN=$(python3 -c "import json, sys; print(json.load(open(sys.argv[1]))['access_token'])" "${WORK_AUTH}/sts_resp.json")

            # 2. Impersonate jenkins-gke-deployer SA for a short-lived GCP access token
            IAM_HTTP=$(curl -sS -o "${WORK_AUTH}/iam_resp.json" -w "%{http_code}" \
              -X POST "https://iamcredentials.googleapis.com/v1/projects/-/serviceAccounts/${GCP_SA_EMAIL}:generateAccessToken" \
              -H "Authorization: Bearer ${STS_TOKEN}" \
              -H "Content-Type: application/json" \
              -d '{"scope": ["https://www.googleapis.com/auth/cloud-platform"]}')

            echo "IAMCredentials HTTP status: ${IAM_HTTP}"
            if [ "$IAM_HTTP" -lt 200 ] \vert{}\vert{} [ "$IAM_HTTP" -ge 300 ]; then
              echo "IAMCredentials error body:"
              cat "${WORK_AUTH}/iam_resp.json"
              exit 1
            fi

            GCP_ACCESS_TOKEN=$(python3 -c "import json, sys; print(json.load(open(sys.argv[1]))['accessToken'])" "${WORK_AUTH}/iam_resp.json")

            # 3. Build a standalone kubeconfig with static bearer token (bypasses gke-gcloud-auth-plugin)
            export KUBECONFIG="${WORK_AUTH}/kubeconfig"
            cp "$BASE_KUBECONFIG" "${WORK_AUTH}/base_kubeconfig"
            chmod 600 "${WORK_AUTH}/base_kubeconfig" "$KUBECONFIG"

            CONTEXT_NAME=$(KUBECONFIG="${WORK_AUTH}/base_kubeconfig" kubectl config current-context)
            CLUSTER_NAME=$(KUBECONFIG="${WORK_AUTH}/base_kubeconfig" kubectl config view -o jsonpath="{.contexts[?(@.name==\"${CONTEXT_NAME}\")].context.cluster}")
            SERVER_URL=$(KUBECONFIG="${WORK_AUTH}/base_kubeconfig" kubectl config view -o jsonpath="{.clusters[?(@.name==\"${CLUSTER_NAME}\")].cluster.server}")
            CA_DATA=$(KUBECONFIG="${WORK_AUTH}/base_kubeconfig" kubectl config view --raw -o jsonpath="{.clusters[?(@.name==\"${CLUSTER_NAME}\")].cluster.certificate-authority-data}")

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

            # 4. Deploy to GKE
            kubectl create namespace "$GKE_NAMESPACE" --dry-run=client -o yaml | kubectl apply -f -
            kubectl apply -f "$K8S_MANIFEST" -n "$GKE_NAMESPACE"

            FULL_IMAGE="${REGISTRY_HOST}/${REG_USER}/${IMAGE_NAME}:${IMAGE_TAG}"
            kubectl set image "deployment/${GKE_DEPLOYMENT}" \
              "${GKE_DEPLOYMENT}=${FULL_IMAGE}" \
              -n "$GKE_NAMESPACE"

            kubectl rollout status "deployment/${GKE_DEPLOYMENT}" \
              -n "$GKE_NAMESPACE" \