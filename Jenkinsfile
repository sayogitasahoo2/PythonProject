pipeline {
  agent none
  parameters {
    string(name: 'GCP_PROJECT_ID', defaultValue: 'project-c36e7c59-bf2d-4942-8f5', description: '')
    string(name: 'GKE_CLUSTER', defaultValue: 'gke-jenkins', description: '')
    string(name: 'GKE_LOCATION', defaultValue: 'us-central1-a', description: '')
    string(name: 'GKE_NAMESPACE', defaultValue: 'jenkins-deploy', description: '')
    choice(name: 'GCP_AUTH_MODE', choices: ['WIF', 'KEY_FILE'], description: '')
    booleanParam(name: 'AUTO_ROLLBACK', defaultValue: true, description: '')
  }
  environment {
    REPO_URL      = 'https://github.com/sayogitasahoo2/docker.git'
    JENKINS_IMAGE = 'sayogita/jenkins-devops:v2'
    IMAGE_NAME    = 'docker.io/sayogitasahoo2/python-app'
  }
  stages {
    stage('Checkout') {
      agent { docker { image "${env.JENKINS_IMAGE}" } }
      steps {
        git branch: 'main', url: "${env.REPO_URL}"
        sh '''
          set -euo pipefail
          TAG="${BUILD_NUMBER}-$(git rev-parse --short=7 HEAD)"
          printf 'IMAGE_TAG=%s\nFULL_IMAGE=%s:%s\n' "$TAG" "${IMAGE_NAME}" "$TAG" > .build_meta
        '''
      }
    }
    stage('Build & Push (Kaniko)') {
      agent { docker { image 'gcr.io/kaniko-project/executor:debug'; args '--entrypoint=""' } }
      steps {
        withCredentials([usernamePassword(credentialsId: 'dockerhub-creds', usernameVariable: 'U', passwordVariable: 'P')]) {
          sh '''
            set -euo pipefail
            . ./.build_meta
            mkdir -p /kaniko/.docker
            AUTH=$(printf '%s:%s' "$U" "$P" | base64 | tr -d '\n')
            printf '{"auths":{"https://index.docker.io/v1/":{"auth":"%s"}}}' "$AUTH" > /kaniko/.docker/config.json
            /kaniko/executor --context="${WORKSPACE}/app" --dockerfile="${WORKSPACE}/app/Dockerfile" \
              --destination="${FULL_IMAGE}" --destination="${IMAGE_NAME}:latest"
          '''
        }
      }
      post { always { sh 'rm -f /kaniko/.docker/config.json || true' } }
    }
    stage('Approve Production Rollout') {
      steps { timeout(time: 30, unit: 'MINUTES') { input message: 'Promote to production?', ok: 'Promote' } }
    }
    stage('Deploy & Rollback') {
      agent { docker { image "${env.JENKINS_IMAGE}" } }
      steps {
        script {
          def credId = (params.GCP_AUTH_MODE == 'WIF') ? 'jenkins-wif-creds' : 'gcp-sa-key'
          withCredentials([file(credentialsId: credId, variable: 'CRED')]) {
            try {
              sh '''
                set -euo pipefail
                . ./.build_meta
                export KUBECONFIG="${WORKSPACE}/.kube/config" CLOUDSDK_CONFIG="${WORKSPACE}/.gcloud"
                mkdir -p "$(dirname "$KUBECONFIG")" "$CLOUDSDK_CONFIG"
                if [ "${GCP_AUTH_MODE}" = "WIF" ]; then gcloud auth login --cred-file="$CRED" --quiet; else gcloud auth activate-service-account --key-file="$CRED"; fi
                gcloud container clusters get-credentials "${GKE_CLUSTER}" --zone "${GKE_LOCATION}" --project "${GCP_PROJECT_ID}"
                kubectl apply -n "${GKE_NAMESPACE}" -f k8s/
                kubectl set image deployment/python-app python-app="${FULL_IMAGE}" -n "${GKE_NAMESPACE}"
                kubectl rollout status deployment/python-app -n "${GKE_NAMESPACE}" --timeout=180s
              '''
            } catch (err) {
              if (params.AUTO_ROLLBACK) {
                sh 'export KUBECONFIG="${WORKSPACE}/.kube/config"; kubectl rollout undo deployment/python-app -n "${GKE_NAMESPACE}"'
              }
              throw err
            }
          }
        }
      }
    }
  }
  post {
    always {
      node('built-in') {
        sh 'rm -rf .kube .gcloud .build_meta || true'
      }
    }
  }
}