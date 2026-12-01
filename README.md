# secwatch

웹 서비스의 보안 취약점을 찾아 알려 주는 점검 서비스입니다.

## 실행

```bash
export SECWATCH_ENCRYPTION_KEY="$(openssl rand -base64 32)"   # 처음 한 번만 만들고 따로 보관
docker compose up -d --wait   # MySQL
./gradlew bootRun             # http://localhost:8080
```

`SECWATCH_ENCRYPTION_KEY`는 디스코드 웹훅 주소를 DB에 암호화해 저장하는 키입니다. 없거나 32바이트가 아니면 앱이 시작하지 않습니다. 키를 바꾸거나 잃어버리면 저장해 둔 웹훅 주소를 풀 수 없으니, 처음 만든 키를 계속 같은 값으로 넣어주세요. 키는 저장소에 올리지 않습니다.

사이트 점검의 Basic 인증 아이디와 비밀번호는 저장하지 않습니다. 점검할 때마다 입력하고, 그 점검에만 씁니다.

`GEMINI_API_KEY`를 넣으면 점검이 끝난 뒤 취약점마다 쉬운 한국어 요약을 만듭니다. 키는 [Google AI Studio](https://aistudio.google.com)에서 만듭니다. 없으면 요약 없이 유형 설명만 보여주고, 앱과 점검은 그대로 돕니다. 보내는 것은 공개된 취약점 원문(OSV의 요약과 상세 설명)뿐이고, 프로젝트 이름과 도메인과 의존성 목록은 보내지 않습니다. 무료 등급에서는 보낸 내용이 Google의 서비스 개선에 쓰일 수 있습니다. 모델과 한 번에 묶는 수는 `secwatch.explain.model`과 `secwatch.explain.batch-size`로 바꿉니다.

## 테스트

```bash
./gradlew test
```

Docker가 켜져 있어야 합니다.
