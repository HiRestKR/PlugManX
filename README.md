# PlugManX 1.0.0

서버를 끄지 않고 플러그인을 불러오고, 내리고, 다시 불러오는 플러그인입니다.
Leaf 26.3, Paper 26.3, Velocity 4.3용으로 새로 만들었습니다.
메시지는 한국어만 지원합니다.

## 어떤 파일을 쓰나요

서버마다 jar 파일이 따로 있습니다. 서버에 맞는 파일 하나만 `plugins` 폴더에 넣으세요.

| 파일 | 서버 |
|---|---|
| `PlugManX-Leaf-26.3-1.0.0.jar` | Leaf 26.3 |
| `PlugManX-Paper-26.3-1.0.0.jar` | Paper 26.3 |
| `PlugManX-Velocity-4.3-1.0.0.jar` | Velocity 4.3 |

jar 파일은 이 저장소의 Releases에서 받습니다. 직접 빌드할 수도 있습니다.

## 필요한 것

- Java 25
- 위 표에 적힌 서버 버전
- Spigot, Folia, BungeeCord와 이전 서버 버전은 지원하지 않습니다.

시작할 때 서버 빌드를 확인합니다.
확인된 빌드가 아니면 콘솔에 알립니다.
`showPaperWarning`을 끄면 이 알림이 사라집니다.
자세한 내용은 [문제해결](docs/문제해결.md)을 보세요.

## 설치

1. 서버를 끕니다.
2. 맞는 jar 파일을 `plugins` 폴더에 넣습니다.
3. 서버를 켭니다.
4. 콘솔에 `PlugManX 1.0.0 준비 완료`가 나오는지 봅니다.

설정 파일은 처음 켤 때 만들어집니다.
Leaf와 Paper는 `plugins/PlugManX` 폴더에 만듭니다.
Velocity도 같은 이름의 폴더를 씁니다.

## 3.2.1에서 옮겨 올 때

기존 jar를 지우고 새 jar를 넣으면 됩니다.
처음 켤 때 설정을 자동으로 옮깁니다.

| 항목 | 어떻게 되나요 |
|---|---|
| `config.yml` | 값은 그대로 두고 새 형식으로 바꿉니다. 이전 파일은 `backup` 폴더에 보관합니다. |
| `auto-load`, `auto-unload`, `auto-reload` | 기능이 없어져 설정에서 지웁니다. |
| `reloadDependentsMode` | 이전 값을 그대로 둡니다. 새 기본값은 `LINKED`입니다. |
| `ignored-plugins` | 그대로 두되 `packetevents`가 없으면 더합니다. |
| `messages.yml` | 한국어 파일로 바꿉니다. 이전 파일은 `backup` 폴더에 보관합니다. |
| `resourcemaps.yml` | 더 쓰지 않아 `backup` 폴더로 옮깁니다. |

Velocity는 `plugins/plugmanvelocity/config.yml`이 있고 새 설정이 없으면 그 값을 가져옵니다.

다시 불러오는 방식(`reloadmode`)은 그대로 있습니다.
자동으로 불러오고 내리는 기능은 없어졌습니다.
Modrinth와 Hangar가 아닌 곳에서 업데이트를 찾는 기능도 없어졌습니다.

## 명령어

명령어는 `/plugman`이고 짧게 `/plm`도 됩니다.
Velocity는 콘솔에서만 쓸 수 있고 명령어는 `plugmanvelocity`입니다.
콘솔에서 `plugman`이나 `plm`이라고 쳐도 같은 명령어가 실행됩니다.
플레이어에게는 보이지 않으므로 뒤에 있는 서버의 `/plugman`을 가리지 않습니다.

`plugman.admin` 권한이 있으면 아래 권한을 모두 가진 것으로 봅니다.
기본값은 관리자(op)입니다.

| 명령어 | 뜻 | 권한 |
|---|---|---|
| `help` | 도움말 | `plugman.help` |
| `list [-v]` | 플러그인 목록 | `plugman.list` |
| `info <플러그인>` | 정보 | `plugman.info` |
| `deps <플러그인>` | 의존 관계 | `plugman.deps` |
| `usage <플러그인>` | 등록한 명령어 | `plugman.usage` |
| `lookup <명령어>` | 명령어의 주인 | `plugman.lookup` |
| `load <이름>` | `plugins` 폴더의 파일을 불러옴 | `plugman.load` |
| `unload <플러그인>` | 내리기 | `plugman.unload` |
| `reload <플러그인\|all>` | 다시 불러오기 | `plugman.reload`, `all`은 `plugman.reload.all` |
| `restart <플러그인\|all>` | 다시 시작 (`reload`와 같게 처리) | `plugman.restart`, `all`은 `plugman.restart.all` |
| `enable <플러그인\|all>` | 켜기 | `plugman.enable`, `all`은 `plugman.enable.all` |
| `disable <플러그인\|all>` | 끄기 | `plugman.disable`, `all`은 `plugman.disable.all` |
| `dryrun [작업] <플러그인\|all>` | 미리 보기. 바뀌는 것은 없습니다. | `plugman.dryrun` |
| `report [last [개수]\|leaks\|보고서번호\|플러그인]` | 작업 결과와 메모리 확인 | `plugman.report` |
| `check <플러그인\|all> [-f]` | 새 버전 확인 | `plugman.check`, `all`은 `plugman.check.all` |
| `dump` | 플러그인 목록을 파일로 저장 | `plugman.dump` |
| `reloadconfig` | 설정과 메시지를 다시 읽음 | `plugman.reloadconfig` |
| `reloadmode [방식]` | 함께 다시 불러오는 방식 보기와 바꾸기 | `plugman.reloadmode` |
| `gui` | 관리 화면 (Leaf, Paper에서 게임 안에서만) | `plugman.gui` |

`plugman.update`도 정의되어 있지만 지금은 어떤 기능에도 쓰이지 않습니다.

### 옵션과 단어

| 옵션 | 쓸 수 있는 명령어 | 뜻 |
|---|---|---|
| `--force` | load, unload, reload, restart, enable, disable, dryrun | 위험하다고 막은 작업을 시도합니다. |
| `--data` | load, reload, restart, dryrun | 작업 뒤에 서버의 데이터를 다시 읽습니다. Velocity에는 없습니다. |
| `-v` | list | 버전도 함께 보여 줍니다. |
| `-f` | check | 결과를 `updates.txt` 파일로 저장합니다. |
| `confirm` | load, unload, reload, restart, enable, disable, dryrun | 함께 처리하는 플러그인이 10개를 넘을 때 끝에 붙입니다. |

`all` 대신 `*`도 쓸 수 있습니다.
`dryrun` 뒤에 작업 이름이 없으면 `reload`로 봅니다.
`reloadmode`에는 `LINKED`, `ALL`, `REQUIRED_ONLY`, `OFF` 중 하나를 적습니다.
`report`에서 `last` 뒤의 개수는 1부터 20까지입니다.

## 다시 불러올 때 일어나는 일

1. 함께 처리할 플러그인과 순서를 정합니다.
2. 새 jar를 검사하고 이전 jar를 보관합니다.
3. 플러그인이 맡긴 상태 값을 받아 둡니다.
4. 플러그인을 끕니다.
5. 플러그인이 서버에 남긴 것을 정리합니다.
6. 이전 작업이 끝나기를 최대 2초 기다립니다.
7. 새 jar를 불러오고 켭니다. 여러 개를 함께 처리할 때는 서버 시작처럼 모두 불러온 다음 켭니다.
8. 명령어를 다시 등록합니다.
9. 마무리하고 상태 값을 돌려줍니다.
10. 내린 플러그인이 메모리에서 사라지는지 지켜봅니다.

한 단계라도 실패하면 함께 처리한 플러그인 전체를 이전 jar로 되돌립니다.
되돌아오지 못한 플러그인과 그 플러그인이 꼭 필요한 플러그인만 내려간 채로 남습니다.
새 jar는 `plugins` 폴더에 그대로 남습니다.

## 무엇이 되나요

작업 전에 jar를 검사해 아래 네 가지로 나눕니다.
`dryrun`으로 미리 볼 수 있습니다.
자세한 목록은 [한계](docs/한계.md)에 있습니다.
WorldGuard 플래그를 등록하는 플러그인을 다시 불러오면 WorldGuard도 함께 다시 불러옵니다.
함께 부르는 방식이 `OFF`이거나 WorldGuard가 보호되어 있으면 거부합니다.

| 구분 | 예 | 어떻게 하나요 |
|---|---|---|
| 그대로 됩니다 | 명령어, 이벤트, 작업, 서비스, 조합법, 권한 | 옵션이 필요 없습니다. |
| `--data`가 필요합니다 | 태그, 내장 데이터팩 | `--data`를 붙입니다. 안 붙이면 플러그인은 올라오지만 데이터는 적용되지 않습니다. |
| `--force`가 필요합니다 | 새 레지스트리 항목 등록, 사용 중인 월드 생성기, 의존하는 플러그인이 있는 내리기와 끄기 | `--force`를 붙여 시도합니다. 레지스트리는 접속자가 없을 때만 됩니다. |
| 거부합니다 | 서버를 켤 때만 되는 레지스트리 변경, 보호된 플러그인, 필요한 플러그인이 없는 경우 | 작업을 하지 않고 이유를 알립니다. 서버를 다시 시작해야 할 수 있습니다. |

보호된 플러그인은 `ignored-plugins`에 적힌 것입니다.
PlugManX는 이 플러그인을 건드리지 않습니다.

## 되돌리기와 보고서

- 이전 jar는 `plugins/PlugManX/jars` 폴더에 보관합니다.
- 실패하면 이전 jar로 되돌립니다. 되돌리지 못한 플러그인과 그 플러그인이 꼭 필요한 플러그인만 내려간 채로 남고 이유를 알립니다. 나머지는 켜져 있습니다.
- 작업마다 보고서를 `plugins/PlugManX/reports` 폴더에 씁니다.
- `/plugman report`로 마지막 결과를 봅니다.
- `/plugman report leaks`는 내린 플러그인이 메모리에서 사라졌는지 알려 줍니다.
- 되돌릴 jar가 없거나 플러그인이 데이터를 바꾼 경우는 되돌릴 수 없습니다.

## 문서

| 문서 | 내용 |
|---|---|
| [설정](docs/설정.md) | `config.yml`의 모든 항목 |
| [API](docs/API.md) | 다른 플러그인이 쓰는 API |
| [한계](docs/한계.md) | 하지 못하는 것과 조심할 것 |
| [문제해결](docs/문제해결.md) | 거부, 되돌림, 누수가 났을 때 |

## 빌드

JDK 25가 필요합니다. Gradle은 저장소에 든 wrapper가 내려받습니다.

```bash
./gradlew clean build verifyJars verifyApiTwins
```

완성된 jar는 `build/dist`에 생깁니다.
GitHub Actions도 같은 명령으로 빌드만 확인합니다. 서버는 띄우지 않습니다.

| 모듈 | 내용 |
|---|---|
| `core` | 서버와 무관한 공통 코드. 세 jar에 모두 들어갑니다. |
| `leaf`, `paper`, `velocity` | 서버별 코드 |

`leaf`와 `paper`의 `bukkit.com.rylinaux.plugman.api`는 다른 플러그인이 쓰는 API입니다. 두 벌은 항상 같아야 하며 `verifyApiTwins`가 확인합니다.

## 스냅샷 정책

Leaf는 스냅샷만 배포하고 오래된 스냅샷은 사라질 수 있습니다.

1. 빌드는 `gradle.properties`의 `leafDevBundle`과 `leafApi`에 고정됩니다. 둘은 함께 확인한 한 쌍이므로 함께 바꿉니다. 같은 값이 jar의 manifest에도 적힙니다.
2. 이 번들은 Leaf 저장소에서 spark-paper, spark-api, ConfigurationMaster-API도 가져옵니다. 버전은 번들이 정하며 `gradle.properties`의 `leafSparkPaper`, `leafSparkApi`, `leafConfigurationMaster`에 같은 값을 적습니다. 쌍을 바꾸면 이 세 값도 맞춥니다. 다르면 `mirrorLeaf`가 실패합니다.
3. 새 쌍을 확인한 날 `./gradlew mirrorLeaf -PleafMirror=<저장소 밖 폴더>`로 사본을 만듭니다. 사본에는 위 다섯 가지의 고정된 버전이 들어갑니다. 그 밖의 라이브러리는 Maven Central, PaperMC 같은 공개 저장소와 Mojang에서 그대로 받으므로 인터넷은 필요합니다. 사본에는 서버 패치가 들어 있으므로 Git에 넣거나 배포하지 않습니다.
4. Leaf 저장소에서 사라졌으면 `-PleafMirror=<폴더>`를 붙여 빌드합니다. 사본이 없으면 두 `maven-metadata.xml`에서 가장 새로운 쌍을 찾아 `-PleafDevBundle=<버전> -PleafApi=<버전>`으로 넘깁니다.
5. 배포판에는 `-SNAPSHOT` 버전을 쓰지 않습니다. 쌍을 바꾸면 격리된 서버에서 다시 확인합니다.

Leaf 스냅샷이 사라지면 GitHub Actions 빌드도 실패할 수 있습니다.

## 라이선스와 출처

MIT 라이선스입니다. 전문은 [LICENSE.md](LICENSE.md)에 있습니다.

[Test-Account666/PlugManX](https://github.com/Test-Account666/PlugManX) 3.2.1의 포크이며, PlugManX는 rylinaux(Ryan Clancy)의 PlugMan에서 나왔습니다.
