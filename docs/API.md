# 플러그인 개발자용 API

다른 플러그인이 PlugManX와 함께 일할 때 쓰는 API입니다.
Leaf와 Paper는 `bukkit.com.rylinaux.plugman.api` 패키지를 씁니다.
두 서버의 API는 같습니다.
Velocity는 `kr.hirest.plugman.velocity.api` 패키지를 씁니다.

API 버전은 `PlugManAPI.apiVersion()`으로 읽습니다. 1.0.0은 2입니다.

## 할 수 있는 일

| 일 | 설명 |
|---|---|
| 상태 넘기기 | 다시 불러오기 전에 값을 맡기고, 다시 켜진 뒤에 돌려받습니다. |
| 이벤트 받기 | 작업이 시작될 때와 끝날 때 알림을 받습니다. |
| 작업 중인지 보기 | `PlugManAPI.isOperationRunning()` |
| 내려도 되는지 답하기 | Leaf와 Paper에서 플러그인이 직접 답합니다. |

## 의존 설정

API는 Maven 저장소에 올라가 있지 않습니다.
받은 jar 파일을 컴파일에만 쓰는 의존으로 지정하세요.

Gradle Kotlin DSL 예입니다.

```kotlin
dependencies {
    compileOnly(files("libs/PlugManX-Leaf-26.3-1.0.0.jar"))
}
```

Paper는 `PlugManX-Paper-26.3-1.0.0.jar`, Velocity는 `PlugManX-Velocity-4.3-1.0.0.jar`를 같은 방법으로 지정합니다.

jar를 플러그인 안에 넣지 마세요.
PlugManX가 없는 서버에서도 플러그인이 켜지게 하려면 아래처럼 합니다.

- `plugin.yml`에 `softdepend: [ PlugManX ]`를 적습니다. `paper-plugin.yml`을 쓰면 `dependencies.server.PlugManX`를 `required: false`로 적습니다. Velocity는 `@Dependency(id = "plugmanvelocity", optional = true)`를 적습니다.
- API를 부르는 코드는 별도 클래스에 둡니다.
- 그 클래스는 PlugManX가 있을 때만 씁니다.

## 상태 넘기기 (Leaf, Paper)

`StateKeeper`를 등록하면 플러그인을 다시 불러오기 직전에 `saveState`를 부릅니다.
`StateWriter.put`으로 맡긴 값은 새 플러그인이 `PlugManAPI.handedState`로 받습니다.

규칙입니다.

- 플러그인마다 하나만 등록할 수 있습니다. 이미 있으면 `false`를 돌려줍니다.
- 다시 불러오거나 다시 시작할 때만 부릅니다.
- 메인 스레드에서 부르며, 아무것도 끄기 전에 부릅니다.
- 값은 메모리에만 있고 작업이 끝나면 지워집니다.
- 맡길 수 있는 값은 문자열, 숫자, `UUID`, `java.time` 값, JDK나 서버의 열거형, 그것들의 목록, 집합, 맵, 기본형 배열입니다. `Location`, `Vector`, `NamespacedKey`, `Color`, `ItemStack`, `Component` 같은 서버 종류도 됩니다.
- 플러그인 자신의 클래스는 맡길 수 없습니다. 예전 클래스 로더가 남기 때문입니다. 넘기면 `IllegalArgumentException`이 납니다.
- `saveState`에서 오류가 나면 그때까지 맡긴 값도 모두 버립니다.
- 값은 복사해서 맡기므로 나중에 원본을 바꿔도 전해지지 않습니다.
- 받을 수 있는 때는 `onLoad`, `onEnable`, 작업이 끝났다는 이벤트 안입니다. 그 뒤에는 비어 있습니다.
- 메인 스레드가 아닌 곳에서 `handedState`를 부르면 `IllegalStateException`이 납니다.
- PlugManX가 꺼지면 등록이 모두 사라집니다. 다시 켜진 뒤에 등록하세요.

```java
// File: CounterPlugin.java
import org.bukkit.plugin.java.JavaPlugin;

public final class CounterPlugin extends JavaPlugin {
    private int counter;

    @Override
    public void onEnable() {
        if (getServer().getPluginManager().getPlugin("PlugManX") != null) PlugManLink.start(this);
    }

    void restore(int value) {
        counter = value;
    }

    int counter() {
        return counter;
    }
}
```

```java
// File: PlugManLink.java
import bukkit.com.rylinaux.plugman.api.PlugManAPI;

final class PlugManLink {
    private PlugManLink() {
    }

    static void start(CounterPlugin plugin) {
        PlugManAPI.handedState(plugin).ifPresent(state -> {
            plugin.getLogger().info("이전 버전: " + state.fromVersion() + ", 되돌림: " + state.afterRollback());
            state.get("counter", Integer.class).ifPresent(plugin::restore);
        });
        PlugManAPI.registerStateKeeper(plugin, out -> out.put("counter", plugin.counter()));
    }
}
```

`get(키, 종류)`는 값의 종류가 다르면 빈 값을 돌려줍니다.
`afterRollback()`이 `true`이면 새 jar가 실패해 이전 jar를 다시 올린 것입니다.
`keys()`는 맡겨진 키를 모두 돌려줍니다.

## 상태 넘기기 (Velocity)

Velocity는 같은 모양이고 몇 가지가 다릅니다.

- 플러그인은 메인 객체로 가리킵니다.
- `saveState`는 플러그인의 실행기에서 불리며 PlugManX는 최대 5초 기다립니다. 늦으면 맡긴 값을 모두 버립니다.
- 시간이 지난 뒤에 `put`을 부르면 `IllegalStateException`이 납니다.
- 맡길 수 있는 값은 JDK 값, 목록, 집합, 맵, 기본형 배열, 프록시의 `Key`와 `Component`입니다.
- 받을 수 있는 때는 생성자, `ProxyInitializeEvent`, 작업이 끝났다는 이벤트 안입니다.
- `handedState`는 어느 스레드에서나 부를 수 있습니다.

```java
// File: ProxyCounterPlugin.java
import com.google.inject.Inject;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.plugin.Dependency;
import com.velocitypowered.api.plugin.Plugin;
import kr.hirest.plugman.velocity.api.PlugManAPI;
import org.slf4j.Logger;

@Plugin(id = "proxycounter", name = "ProxyCounter", version = "1.0.0",
    dependencies = @Dependency(id = "plugmanvelocity", optional = true))
public final class ProxyCounterPlugin {
    private final Logger logger;
    private volatile int counter;

    @Inject
    public ProxyCounterPlugin(Logger logger) {
        this.logger = logger;
    }

    @Subscribe
    public void onInit(ProxyInitializeEvent event) {
        try {
            link();
        } catch (NoClassDefFoundError e) {
            logger.info("PlugManX가 없습니다.");
        }
    }

    private void link() {
        PlugManAPI.handedState(this).ifPresent(state ->
            state.get("counter", Integer.class).ifPresent(value -> counter = value));
        PlugManAPI.registerStateKeeper(this, out -> out.put("counter", counter));
    }
}
```

## 이벤트

작업 하나(함께 처리하는 플러그인 묶음 하나)마다 두 이벤트가 한 번씩 일어납니다.
`all`은 묶음이 여러 개일 수 있습니다.
둘 다 취소할 수 없고 문자열과 값만 들어 있어서, 듣는 쪽이 클래스 로더를 붙잡지 못합니다.

| 이벤트 | 때 | 담긴 것 |
|---|---|---|
| `PlugManPreOperationEvent` | 거부가 모두 끝나고 작업이 시작되기 직전 | `operation()`, `plugins()`, `data()`, `force()` |
| `PlugManPostOperationEvent` | 모두 다시 올라오거나 내려간 뒤. 누수 추적과 보고서 앞 | `operation()`, `plugins()`, `success()`, `rolledBack()`, `failedPlugin()`, `failedStep()` |

- `operation()`은 `load`, `unload`, `reload`, `enable`, `disable`, `restart` 중 하나입니다. 소문자입니다.
- `failedPlugin()`과 `failedStep()`은 `Optional`입니다. 실패가 없으면 비어 있습니다.
- `success()`가 `false`이면 어느 단계든 실패한 것입니다.
- `rolledBack()`이 `true`이면 이전 jar를 다시 올렸습니다.
- 사후 이벤트 안에서도 `handedState`가 답합니다.
- Velocity에서 `data()`는 항상 `false`입니다.

Leaf와 Paper는 메인 스레드에서 보냅니다.
Velocity는 프록시의 이벤트 관리자로 보내며 PlugManX가 최대 5초 기다립니다.

```java
// File: OperationListener.java
import bukkit.com.rylinaux.plugman.api.PlugManPostOperationEvent;
import bukkit.com.rylinaux.plugman.api.PlugManPreOperationEvent;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;

public final class OperationListener implements Listener {
    @EventHandler
    public void onPre(PlugManPreOperationEvent event) {
        System.out.println(event.operation() + " 시작: " + event.plugins() + ", 강제: " + event.force());
    }

    @EventHandler
    public void onPost(PlugManPostOperationEvent event) {
        var failed = event.failedPlugin().orElse("없음");
        System.out.println(event.operation() + " 끝, 성공: " + event.success() + ", 되돌림: " + event.rolledBack() + ", 실패한 플러그인: " + failed);
    }
}
```

```java
// File: ProxyOperationListener.java
import com.velocitypowered.api.event.Subscribe;
import kr.hirest.plugman.velocity.api.PlugManPostOperationEvent;
import kr.hirest.plugman.velocity.api.PlugManPreOperationEvent;

public final class ProxyOperationListener {
    @Subscribe
    public void onPre(PlugManPreOperationEvent event) {
        System.out.println(event.operation() + " 시작: " + event.plugins());
    }

    @Subscribe
    public void onPost(PlugManPostOperationEvent event) {
        System.out.println(event.operation() + " 끝, 성공: " + event.success());
    }
}
```

## 내려도 되는지 답하기 (Leaf, Paper)

내리기, 끄기, 다시 불러오기, 다시 시작하기 전에 PlugManX가 플러그인에게 물어보게 할 수 있습니다.
`GentleUnload`를 구현해 등록합니다.
`askingForGentleUnload()`가 `false`를 돌려주면 그 작업을 거부합니다.
`true`이면 내려도 된다는 뜻입니다.

| 메서드 | 뜻 |
|---|---|
| `pleaseAddMeToGentleUnload(plugin, gentleUnload)` | 등록합니다. 이미 있으면 `false`입니다. |
| `getGentleUnloads()` | 등록된 것의 사본을 돌려줍니다. |
| `iDoNotWantToBeUnOrReloaded(plugin)` | 항상 거부하는 것을 등록합니다. 이름이나 `Plugin`을 줍니다. |

```java
// File: OnlyWhenIdle.java
import bukkit.com.rylinaux.plugman.api.GentleUnload;
import bukkit.com.rylinaux.plugman.api.PlugManAPI;
import org.bukkit.plugin.Plugin;

public final class OnlyWhenIdle implements GentleUnload {
    private volatile boolean busy;

    public static OnlyWhenIdle register(Plugin plugin) {
        var guard = new OnlyWhenIdle();
        PlugManAPI.pleaseAddMeToGentleUnload(plugin, guard);
        return guard;
    }

    public void busy(boolean value) {
        busy = value;
    }

    @Override
    public boolean askingForGentleUnload() {
        return !busy;
    }
}
```

작업 중인지 보려면 `PlugManAPI.isOperationRunning()`을 씁니다.
어느 스레드에서나 부를 수 있고, PlugManX가 꺼져 있으면 `false`입니다.
