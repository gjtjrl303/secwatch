# Gradle SBOM 검증 기록

실행일: 2026-12-01

일부러 오래된 라이브러리를 넣은 작은 Gradle 프로젝트에서 CycloneDX SBOM을 만들고, 우리 서비스와 Grype로 각각 점검해 결과를 비교했습니다. SBOM 읽기가 Gradle 프로젝트의 라이브러리를 빠짐없이 읽는지, 읽은 결과로 취약점을 제대로 찾는지 확인하는 것이 목적입니다.

## 조건
| 항목 | 값 |
| --- | --- |
| 대상 | 아래 `build.gradle.kts`로 만든 샘플 프로젝트(모듈 1개) |
| SBOM 생성 | CycloneDX Gradle 플러그인 3.6.1, `cyclonedxDirectBom` 작업, CycloneDX 1.6 JSON, Gradle 8.12.1 |
| 비교 도구 | Grype v0.122.1(공식 GitHub 릴리스, 체크섬 확인), 취약점 데이터베이스 2026-11-30 06:29 UTC 빌드 |
| 우리 서비스 | 이 저장소의 `feat/#44` 브랜치, 실제 OSV(`api.osv.dev`)를 호출 |
| 점검 시점 | 두 도구 모두 2026-12-01 |

샘플에 넣은 라이브러리입니다. 마지막 `slf4j-api`만 알려진 취약점이 없는 최신 버전이고, 나머지는 취약점이 알려진 버전을 골랐습니다.

```kotlin
plugins {
    java
    id("org.cyclonedx.bom") version "3.6.1"
}

repositories { mavenCentral() }

dependencies {
    implementation("org.apache.logging.log4j:log4j-core:2.14.1")
    implementation("com.fasterxml.jackson.core:jackson-databind:2.9.10")
    implementation("org.springframework:spring-webmvc:5.3.17")
    implementation("org.yaml:snakeyaml:1.30")
    implementation("org.apache.commons:commons-text:1.9")
    implementation("com.google.guava:guava:29.0-jre")
    implementation("commons-collections:commons-collections:3.2.1")
    implementation("org.slf4j:slf4j-api:2.0.16")
}
```

## 방법
1. 샘플 폴더에서 `gradle cyclonedxDirectBom`을 실행해 `build/reports/cyclonedx-direct/bom.json`을 만들었습니다. 라이브러리 jar는 내려받기만 하고 실행하지 않았습니다.
2. 같은 SBOM을 Grype로 점검했습니다. `grype sbom:<경로>/bom.json -o json > grype.json`
3. 비교 도구를 실행했습니다. 우리 쪽은 프로젝트를 만들고 SBOM을 가져오면 자동으로 점검이 돌고, 끝난 뒤 저장된 발견 항목을 Grype 결과와 비교합니다.
   ```bash
   VERIFY_INPUT=<경로>/bom.json VERIFY_GRYPE_JSON=<경로>/grype.json \
     ./gradlew cleanTest test --tests '*GrypeComparisonTest' -i
   ```
4. 결과는 `build/verification/comparison.txt`에 저장됩니다. 같은 취약점인지 가리는 규칙은 [Juice Shop 검증 기록](verification-juice-shop.md)과 같습니다. Grype는 Maven 패키지 이름을 `log4j-core`처럼 이름만 적고 우리는 `org.apache.logging.log4j:log4j-core`처럼 그룹까지 적어서, Grype 쪽은 purl에서 그룹과 이름을 꺼내 맞췄습니다.

## 결과
| 항목 | 값 |
| --- | --- |
| SBOM 구성 요소 수 | 25 (직접 넣은 8개와 딸려 온 17개) |
| 우리가 읽은 패키지 수(건너뜀) | 25 (0) |
| 우리 서비스가 찾은 취약점 | 115 |
| Grype가 찾은 취약점 | 115 |
| 둘 다 찾음 | 115 |
| 우리만 찾음 | 0 |
| Grype만 찾음 | 0 |

- 샘플 프로젝트 자신(`metadata.component`)은 라이브러리가 아니라서 읽지 않았고, 구성 요소 25개는 하나도 건너뛰지 않았습니다.
- 직접 넣지 않은 `jackson-core`, `spring-expression`, `commons-lang3`, `log4j-api` 등에서도 취약점을 찾았습니다. SBOM에 딸려 온 라이브러리까지 들어 있어서 함께 점검됩니다.
- 널리 알려진 Log4Shell(CVE-2021-44228), Spring4Shell(CVE-2022-22965), SnakeYAML(CVE-2022-1471), Text4Shell(CVE-2022-42889)이 모두 결과에 들어 있습니다.
- 취약점이 없는 `slf4j-api@2.0.16`은 두 도구 모두 아무것도 찾지 않았습니다.
- Grype 기준 위험도는 Critical 17, High 58, Medium 34, Low 6입니다.
- 가져오기부터 점검까지 끝나는 데 테스트 실행 전체(앱과 MySQL 컨테이너 시작 포함)가 약 42초 걸렸습니다.

## 해석과 한계
- Gradle에서 만든 CycloneDX SBOM을 우리 서비스가 빠짐없이 읽고, Grype와 같은 결과를 낸다는 것을 확인했습니다.
- 두 결과가 완전히 같은 것이 정확하다는 증거는 아닙니다. Grype가 찾은 115건의 번호가 모두 GitHub 보안 권고(GHSA)이고, 우리가 쓰는 OSV도 Maven 취약점을 같은 권고에서 가져옵니다. 출처가 같으니 결과가 같은 것이 자연스럽고, 둘 다 놓친 취약점은 이 비교로 알 수 없습니다.
- 샘플이 작고 쉬운 경우입니다. 모듈 1개, 라이브러리 25개, 널리 알려진 취약점 위주입니다. 여러 모듈을 묶은 프로젝트, 테스트 전용 의존성, 사내 저장소의 라이브러리처럼 purl이 다르게 나올 수 있는 경우는 확인하지 않았습니다.
- 두 도구의 데이터는 계속 바뀝니다. 같은 샘플이라도 날짜가 다르면 숫자가 달라질 수 있습니다.
- Grype 데이터베이스는 디스크에서 약 3.4GB입니다. 같은 비교를 다시 하려면 이만큼의 공간이 필요합니다.
