# 📦 GravitySDK for Android

`GravitySDK` — это мощный инструмент для интеграции персонализированного контента, отслеживания взаимодействия пользователей и отображения кампаний в мобильных Android-приложениях. Он позволяет получать контент по шаблонам, отслеживать события и отображать контент в различных форматах (модальное окно, полноэкранный режим, bottom sheet).

## 📚 Оглавление

- [✨ Возможности](#возможности)
- [🚀 Установка](#установка)
- [⚙️ Инициализация](#инициализация)
- [🔧 Дополнительные параметры initialize](#дополнительные-параметры-initialize)
- [🧑 Пользователь и настройки](#пользователь-и-настройки)
- [📄 Отслеживание и события](#отслеживание-и-события)
- [📈 Взаимодействие](#взаимодействие)
- [🧩 Получение контента](#получение-контента)
- [🖼️ Отображение контента](#отображение-контента)
- [🔒 Блокировка показа](#блокировка-показа)
- [🧱 Inline-контент](#inline-контент)
- [❗ Обработка ошибок](#обработка-ошибок)

## Возможности

- Инициализация SDK с ключом API и параметрами секции
- Настройка контента и прокси
- Отслеживание посещений страниц и пользовательских событий
- Получение контента по шаблону
- Отображение контента в:
    - Модальном окне
    - Bottom sheet
    - Полноэкранном режиме
    - Bottom sheet с рядом товаров
    - Inline — встроенные в верстку view для отображения контента
- Отправка взаимодействий с контентом и продуктами

## Установка

Добавь модуль `gravity_sdk` в свой проект:

```kotlin
dependencies {
  implementation(project(":gravity_sdk"))
}
```

## Подключение готового релиза

Скачайте актуальную ветку `main` публичного репозитория
`Gravity-Field/gravity-sdk-android` (релиз 1.6.1 — коммит `Release 1.6.1`) и скопируйте `gravity_sdk/repository`
в проект приложения под именем `gravity-sdk-repository`.

Добавьте репозиторий в `settings.gradle.kts`:

```kotlin
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven { url = uri("gravity-sdk-repository") }
    }
}
```

Подключите библиотеку в модуле приложения:

```kotlin
dependencies {
    implementation("ai.gravityfield:gravity-sdk:1.6.1")
}
```

Сохраняйте AAR, POM и Gradle metadata вместе, чтобы Gradle разрешал транзитивные
зависимости. Для сценария отзывов дополнительно подключите `inAppPreparation`,
проверку доступности отзыва и свою форму отправки; обновление зависимости само
по себе этот сценарий не включает.

## Инициализация

Для работы SDK необходимо провести базовую инициализацию, передав Context, а также параметры `apiKey` и `section`. Их можно найти в личном кабинете.

```kotlin
GravitySDK.initialize(
  context,
  apiKey = "your-api-key",
  section = "your-section-id",
  gravityEventCallback = { event -> },
)
```

## Настройка демоприложения

Добавьте настройки в корневой `local.properties` (этот файл исключён из Git):

```properties
gravity.demo.apiKey=your-demo-api-key
gravity.demo.section=your-demo-section-id
```

Пересоберите приложение после изменения настроек. Без значений оно покажет
инструкцию настройки и не будет отправлять запросы в SDK. Не коммитьте
`local.properties`, сгенерированный `BuildConfig` или APK с действующим ключом.

Используйте отдельный демонстрационный проект и ключ с минимально необходимыми
правами. Ключ включается в APK и может быть извлечён; локальная настройка
защищает репозиторий, но не делает ключ серверным секретом.
Если ключ уже был закоммичен, замените его: переписывание истории не удаляет
чужие клоны и сохранённые версии diff в GitLab.

## Дополнительные параметры initialize

```kotlin
fun initialize(
  context: Context,
  apiKey: String,
  section: String,
  gravityEventCallback: GravityEventCallback,
  gravityContentCallback: GravityContentCallback,
  productViewBuilder: ProductViewBuilder? = null,
  productFilter: ProductFilter? = null,
  uiSettings: UISettings? = null,
  logLevel: LogLevel = LogLevel.NONE,
  inAppPreparation: InAppPreparation? = null,
)
```

- `productViewBuilder` — кастомная отрисовка карточек продуктов
- `gravityEventCallback` — колбэк, вызываемый при трекинге событий
- `gravityContentCallback` — колбэк с контентом кампании для приложений, которые рисуют его сами. Вызывается в главном потоке с тем же ответом, что возвращают `trackViewNoShow`, `triggerEventNoShow`, `getContentBySelectorWithDetails` и `getContentByCampaignIdWithDetails`. Если колбэк не нужен, не передавайте этот параметр
- `productFilter` — фильтр продуктов
- `uiSettings` — шрифт текстов SDK, например `UISettings(fontResId = R.font.inter)`
- `logLevel` — уровень логирования SDK. По умолчанию `NONE` — лог выключен
- `inAppPreparation` — [подготовка in-app перед показом](#подготовка-in-app-перед-показом)

## Пользователь и настройки

```kotlin
GravitySDK.instance.setUser("user-id","session-id")
// После setUser() все последующие запросы SDK, включая запросы контента
// (getContent*, GravityInlineView, автопоказ in-app), уходят от имени этого пользователя.

GravitySDK.instance.setOptions(
  options = Options(...),
  contentSettings = ContentSettings(...),
  proxyUrl = null,
)
```

`setOptions()` можно вызвать до `initialize()`; настройки сохраняются при повторном `initialize()`. `null` восстанавливает `options` и `contentSettings` по умолчанию и убирает прокси. Если нужно изменить настройки до первой отправки старых записей очереди, вызовите `setOptions()` перед `initialize()`.

## Отслеживание и события

```kotlin
GravitySDK.instance.trackView(
  pageContext = PageContext(...),
  activityContext = context
)

GravitySDK.instance.triggerEvent(
  events = listOf(TriggerEvent(...)),
  pageContext = PageContext(...),
  activityContext = context
)
```

У всех событий есть два необязательных поля:

- `customProps` — дополнительные свойства `Map<String, String>` (только строковые значения: числа передавайте строкой, вложенные объекты и списки сервер не принимает);
- `eventTime` — когда событие произошло (`java.util.Date`). SDK отправляет его в UTC; если не задано, подставляется время вызова `triggerEvent`.

```kotlin
AddToCartEvent(
  value = 99.99,
  productId = "sku-123",
  quantity = 1,
  customProps = mapOf("list" to "search"),
  eventTime = Date(),
)
```

У `CustomEvent` дополнительно есть `cuid` / `cuidType` (идентификатор пользователя, как у `LoginEvent`) и `cart` (список `CartItem`).

## Взаимодействие

```kotlin
GravitySDK.instance.sendContentEngagement(ContentImpressionEngagement(...))
GravitySDK.instance.sendContentEngagement(ContentClickEngagement(content, campaign))
GravitySDK.instance.sendProductEngagement(ProductClickEngagement(...))
```

`ContentClickEngagement` — клик по контенту, который приложение отрисовало само. Не отправляйте его для контента, который рисует SDK: такие клики SDK учитывает сам, и клик посчитается дважды.

`ContentEngagement` — `sealed`-класс: если в приложении есть исчерпывающий `when` по нему, добавьте ветку для `ContentClickEngagement`.

## Получение контента

```kotlin
// модель
val response: ContentResponse? = GravitySDK.instance.getContentBySelector(
  selector = "selector",
  pageContext = PageContext(...),
)

// модель + сырой JSON того же ответа — для собственной отрисовки
val details: GravityDataResponse<ContentResponse>? =
  GravitySDK.instance.getContentBySelectorWithDetails(
    selector = "selector",
    pageContext = PageContext(...),
  )
// также getContentByCampaignIdWithDetails(campaignId, pageContext)
```

`details.json` — весь ответ сервера как `Map<String, Any?>`, включая ключи, которых нет в модели, и `null`. Методы ничего не показывают: `contentLoaded` уходит как раньше, а impression / visible impression приложение отправляет само через `sendContentEngagement`, когда действительно показало контент.

### Произвольные ключи `variables`

Кроме типизированных полей (`elements`, `frameUI`, …) объект `variables` кампании может содержать любые ключи, заданные в дашборде Gravity. Они доступны без разбора сырого JSON:

- `content.rawVariables` — весь объект `variables` как `Map<String, Any?>` (пустой, если `variables` нет);
- `content.variables?.get("<ключ>")` (или `variables["<ключ>"]` на ненулевом `Variables`) — значение по ключу (`Any?`; `null` и если ключа нет, и если в нём записан `null` — различить можно через `content.rawVariables.containsKey("<ключ>")`);
- `content.variables?.valueOf<T>("<ключ>")` — то же, но вернёт значение, только если оно имеет тип `T`. Типы JSON: объекты — `Map<String, Any?>`, массивы — `List<Any?>`, числа — `Number` (целые приходят как `Int`/`Long`, дробные как `Double`), строки — `String`, флаги — `Boolean`.

```kotlin
val campaign = details.data.data.first()
val content = campaign.payload.first().contents.first()

// A/B-параметр, заданный в кампании
val color = content.variables?.valueOf<String>("ab_button_color")
// ...применили к своему UI, показали — сообщаем о показе
GravitySDK.instance.sendContentEngagement(ContentImpressionEngagement(content, campaign))
```

`rawVariables` — **полный** объект `variables`, включая типизированные ключи; типизированные поля и встроенный рендеринг работают как раньше. Набор ключей определяется настройками кампании, SDK их не валидирует.

## Отображение контента

Отображение контента происходит автоматически после вызова одного из методов: `trackView`
или `triggerEvent`

## Блокировка показа

Используй, когда хостовое приложение показывает свои диалоги или приоритетный контент, который не должен перекрываться кампанией Gravity.

```kotlin
GravitySDK.instance.lockPresentation()    // на время своего диалога — кампании не показываются
GravitySDK.instance.unlockPresentation()  // снова разрешить показ
```

- Вызовы идемпотентны, повторный вызов безопасен.
- Во время блокировки контент по-прежнему грузится, но не показывается; уже открытый контент не закрывается.
- Подписка на смену состояния:

```kotlin
GravitySDK.instance.setPresentationLockListener { locked -> }
```

## Inline-контент

`GravityInlineView` (и `GravityInlineListView` для списка кампаний) позволяет встраивать персонализированный контент прямо в верстку экрана.

Добавь view в layout, указав `selector` (для `GravityInlineListView` — `groupSelector`):

```xml
<ai.gravityfield.gravity_sdk.ui.GravityInlineView
  android:layout_width="match_parent"
  android:layout_height="140dp"
  app:selector="homepage_inline_banner"
  app:color="@color/white"
  app:loaderLayout="@layout/loading_indicator" />
```

Передай `PageContext` через `init` — без этого контент не загрузится:

```kotlin
val view = findViewById<GravityInlineView>(R.id.inlineView)
view.init(PageContext(...))
```

У `GravityInlineView` есть необязательные настройки:

```kotlin
view.setPlaceholderId("top")                      // какой плейсхолдер кампании показать
view.setContentHeight(140f)                       // своя высота в dp вместо высоты из кампании
view.setOnLoadedListener { /* контент загружен */ }
```

- В разметке плейсхолдер и высота задаются атрибутами `app:gravityPlaceholderId` и `app:gravityContentHeight`, в `GravityInlineCompose` — параметрами `placeholderId`, `contentHeight` и `onLoaded`. Вместе с `contentHeight` в Compose всегда передавайте `onLoaded`: если колбэк не нужен, укажите `onLoaded = null`, иначе код не скомпилируется.
- Своя высота занята и во время загрузки. Если контента нет, блок сворачивается.
- При смене пользователя блок загружает контент заново.

Для стабильной работы UI `PageContext` для inline-view должен оставаться неизменным в рамках открытого экрана.

Каждый inline-view содержит кеш контента и позиции скролла, привязанный к паре `selector` + `pageContext` (для списков — `groupSelector` + `pageContext`). Это позволяет переиспользовать view в `RecyclerView` без повторной загрузки при пересоздании view. Кеш не используется, если для view заданы плейсхолдер или правила рекомендаций (`setRules`): тогда при пересоздании view контент загружается заново.

При закрытии экрана необходимо очистить кеш, иначе записи будут накапливаться:

```kotlin
override fun onDestroy() {
  GravitySDK.instance.resetInlineViewCache("homepage_inline_banner", pageContext)
  // для GravityInlineListView:
  GravitySDK.instance.resetInlineListViewCache("slider_banner", pageContext)
  super.onDestroy()
}
```

## Обработка ошибок

Перед вызовами SDK, кроме методов UID и настроек `setOptions`, `offlineQueueSettings`, `errorReportingEnabled`, `isFetchContentOnTrack` и `staleContentTimeoutMillis`, необходимо убедиться, что он инициализирован. В противном случае будет выброшено исключение:

```
GravitySDK has not been initialized
```

## Подготовка in-app перед показом

`initialize` принимает необязательный `inAppPreparation`. Обработчик получает контент и кампанию, асинхронно проверяет товары и возвращает контент для показа либо `null`, чтобы пропустить этот in-app и перейти к следующей кампании.

```kotlin
GravitySDK.initialize(
    context,
    apiKey = "your-api-key",
    section = "your-section-id",
    gravityEventCallback = ::handleTrackingEvent,
    productViewBuilder = reviewIntegration.productViewBuilder,
    inAppPreparation = reviewIntegration.preparation(),
)
```

[Пример ReviewPromptIntegration](app/src/main/java/ai/gravityfield/sdk/ReviewPromptIntegration.kt) включает интерфейс клиентского API eligibility, карточку с кнопкой «Оставить отзыв» и обновление локального статуса через `didSubmitReview(sku)` после успешной отправки отзыва. Карточка вызывает `dismissInApp`; SDK закрывает sheet и затем вызывает `onOpenReview` для маршрутизации приложения. В demo-приложении пример подключён через `ReviewPromptCoordinator` после локальной настройки ключа и секции. `DemoReviewEligibilityAPI` проверяет локальный `ReviewStatusStore`; это демонстрация фильтрации, а не серверное API отзывов. В приложении клиента подключите свой API и обновляйте локальный статус только после успешной отправки отзыва.

Обработчик можно написать напрямую:

В примере задайте `selector` кампании отзывов и `fallbackProductViewBuilder` для остальных кампаний. Если у кампании нет selector, ограничьте обработку по `campaign.payload.firstOrNull()?.campaignId`.

```kotlin
import ai.gravityfield.gravity_sdk.models.InAppPreparation
import ai.gravityfield.gravity_sdk.models.filteringProducts

val preparation = InAppPreparation(timeoutMillis = 5_000) { content, campaign ->
    if (campaign.selector != "purchase-reviews") return@InAppPreparation content
    val skus = content.products?.slots.orEmpty()
        .mapNotNull { it.item["sku"] as? String }.distinct()
    if (skus.isEmpty()) return@InAppPreparation null
    val eligible = reviewAPI.eligibleSkus(skus)
    content.filteringProducts { it.item["sku"] in eligible }
}
```

Порядок: `/choose` → существующий синхронный `productFilter` → content-loaded tracking → задержка кампании → `inAppPreparation` → повторная проверка возможности показа → UI и impression-события. Обработчик применяется к автоматическому показу после `trackView`/`triggerEvent`, а также при `open_step`. Получение через `getContentBy*` и inline-виджеты сохраняют прежнее поведение.

- Без обработчика нет ожидания API. Для других кампаний верните исходный `content`.
- `filteringProducts` сохраняет исходные слоты, порядок, tracking-данные и метаданные; пустой результат возвращает `null`. Кампанию, в которой показывать нечего (например, только пустой блок товаров), SDK пропускает и без обработчика.
- Таймаут по умолчанию — 5 секунд. Ошибка, таймаут или некорректный timeout (не положительный либо больше часа) пропускают in-app. Используйте отменяемый suspending API; не блокируйте поток. Отмена родительской coroutine распространяется дальше, например при `dispose`.
- После ожидания проверяются активность Activity, presentation lock и ревизия пользователя. `setUser` и `lockPresentation` инвалидируют ожидающий показ, даже если затем восстановлено прежнее состояние. При навигации внутри одного Activity блокируйте показ через `lockPresentation`. После разблокировки нужен новый view/trigger.
- Пропущенный in-app не отправляет impression/visible impression; content-loaded сохраняет семантику загрузки. Удалённые слоты не монтируются. В своём builder отправляйте клик через `sendProductEngagement`.
- Используйте recently purchased без fallback на непокупавшиеся товары. Правила доставки/отмены/возврата проверяет API eligibility. Запрашивайте кандидатов с запасом: SDK не восполняет удалённые товары.
- Перед запуском проверьте пользователя в `/choose`. Клиентский статус отзывов должен принадлежать текущему аккаунту.

## Закрытие in-app из обычного ProductViewBuilder

Публичный `dismissInApp(contentId, completion)` закрывает только показанный SDK in-app с указанным `contentId`: modal, bottom sheet, full screen, snackbar или tooltip. Inline-контент не закрывается. Тип и сигнатура `ProductViewBuilder` не меняются.

В обработчике кнопки сначала отправьте product click, затем запросите закрытие:

```kotlin
GravitySDK.instance.sendProductEngagement(ProductClickEngagement(slot, content, campaign))
GravitySDK.instance.dismissInApp(content.contentId) { dismissed ->
    if (dismissed) onOpenReview(sku)
}
```

При успешном закрытии completion вызывается на UI-потоке после анимации и удаления in-app с результатом `true`. Если контент не показан, уже закрывается/закрыт или отсутствует, completion получает `false` без ожидания закрытия. При повторном клике пока идёт закрытие возвращается `false`, чтобы не открывать форму дважды. Close-событие отправляет SDK один раз; вручную отправлять его не нужно. Если нужен переход и при отсутствии in-app, обработайте `false` в своей навигации. Вызывайте метод до `dispose()` SDK.

Метод сам не отправляет product click. Кнопку отзывов по-прежнему выбирайте по кампании и используйте текущий builder для обычных рекомендаций.

