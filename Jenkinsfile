pipeline {
  agent any

  options {
    disableConcurrentBuilds()
    timestamps()
    timeout(time: 30, unit: 'MINUTES')
  }

  environment {
    REGISTRY_HOST  = 'docker.io'
    IMAGE_NAME     = 'python-app'
    GCP_PROJECT_ID = 'project-c36e7c59-bf2d-4942-8f5'
    GKE_CLUSTER    = 'gke-jenkins'
    GKE_LOCATION   = 'us-central1-a'
    GKE_NAMESPACE  = 'jenkins-deploy'
    GKE_DEPLOYMENT = 'python-app'
    K8S_MANIFEST   = 'k8s/deployment.yaml'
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
          file(credentialsId: 'gke-kubeconfig', variable: 'KUBECONFIG'),
          file(credentialsId: 'jenkins-wif-creds', variable: 'WIF_CREDS')
        ]) {
          sh '''
            set -euo pipefail
            export PATH="$PATH:/usr/lib/google-cloud-sdk/bin:/opt/google-cloud-sdk/bin"
            export CLOUDSDK_CONFIG="${WORKSPACE}/.gcloud_deploy"
            export CLOUDSDK_CORE_PROJECT="$GCP_PROJECT_ID"
            export CLOUDSDK_CORE_DISABLE_PROMPTS=1

            mkdir -p "$CLOUDSDK_CONFIG"
            chmod 700 "$CLOUDSDK_CONFIG"

            # Stage WIF credential config inside workspace for gcloud / ADC / gke-gcloud-auth-plugin
            cp "$WIF_CREDS" "${CLOUDSDK_CONFIG}/wif-creds.json"
            chmod 600 "${CLOUDSDK_CONFIG}/wif-creds.json"

            export GOOGLE_APPLICATION_CREDENTIALS="${CLOUDSDK_CONFIG}/wif-creds.json"
            export CLOUDSDK_AUTH_CREDENTIAL_FILE_OVERRIDE="${CLOUDSDK_CONFIG}/wif-creds.json"

            # Verify gcloud recognizes an active/impersonated WIF account
            gcloud auth list || true

            # Refresh kubeconfig against the current GKE endpoint (136.71.204.243) if gcloud is authenticated
            if gcloud auth list --filter=status:ACTIVE --format="value(account)" | grep -q .; then
              gcloud container clusters get-credentials "$GKE_CLUSTER" \
                --zone="$GKE_LOCATION" \
                --project="$GCP_PROJECT_ID"
            else
              echo "ERROR: No active gcloud account from jenkins-wif-creds. Verify it is a WIF external_account JSON created via 'gcloud iam workload-identity-pools create-cred-config'."
              exit 1
            fi

            kubectl config current-context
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
      sh '''
        docker logout "$REGISTRY_HOST" >/dev/null 2>&1 || true
        rm -rf .gcloud_deploy || true
      '''
    }
  }
}