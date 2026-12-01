package dev.daw.weightwatcher.widget.remotecompose

import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Parcel
import android.view.View
import android.view.View.MeasureSpec
import android.widget.FrameLayout
import android.widget.RemoteViews
import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.RcPlatformServices
import androidx.compose.remote.core.RemoteComposeBuffer
import androidx.compose.remote.core.SystemClock as RemoteSystemClock
import androidx.compose.remote.core.operations.ColorTheme
import androidx.compose.remote.core.operations.Theme
import androidx.compose.remote.creation.compose.state.AndroidSystemColorMap
import androidx.compose.remote.creation.profile.Profile
import androidx.compose.remote.creation.profile.RcPlatformProfiles
import androidx.compose.remote.player.core.platform.AndroidPaintContext
import androidx.compose.remote.player.core.platform.AndroidRemoteContext
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.testing.junit.testparameterinjector.TestParameter
import com.google.testing.junit.testparameterinjector.TestParameters
import dev.daw.weightwatcher.DataType
import dev.daw.weightwatcher.hours
import dev.daw.weightwatcher.minutes
import dev.daw.weightwatcher.seconds
import dev.daw.weightwatcher.widget.WidgetItemState
import dev.daw.weightwatcher.widget.WidgetState
import java.io.ByteArrayInputStream
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestParameterInjector
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestParameterInjector::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], application = Application::class)
class RemoteWidgetCaptureTest {

  private val context: Context = ApplicationProvider.getApplicationContext()

  @Test
  @Suppress("RestrictedApi")
  fun selectWidgetProfile_version6_returnsWidgetsV6() {
    assertThat(selectWidgetProfile(supportedVersion = 6L))
      .isSameInstanceAs(RcPlatformProfiles.WIDGETS_V6)
  }

  @Test
  @Suppress("RestrictedApi")
  fun selectWidgetProfile_version7_returnsWidgetsV7() {
    assertThat(selectWidgetProfile(supportedVersion = 7L))
      .isSameInstanceAs(RcPlatformProfiles.WIDGETS_V7)
  }

  @Test
  fun captureWidgetRemoteViews_allDataTypes_rendersAfterParcelRoundTripOnSdk36(
    @TestParameter dataType: DataType
  ) =
    runBlocking<Unit> {
      val now = Instant.ofEpochMilli(System.currentTimeMillis())
      val remoteViews: RemoteViews =
        captureWidgetRemoteViews(
          context = context,
          state = WidgetState.Configured(listOf(WidgetItemState.Active(dataType, now))),
          pendingIntentForAction = { WidgetRefreshReceiver.createPendingIntent(context) },
        )

      val unparceled: RemoteViews = parcelRoundTrip(remoteViews)
      val bitmap: Bitmap = renderRemoteViewsToBitmap(unparceled)

      val primaryColor: Int = context.getColor(android.R.color.system_primary_light)
      assertThat(bitmap.containsColor(primaryColor, yRange = 0 until WIDGET_SIZE_PX / 2)).isTrue()
    }

  @Test
  @Suppress("RestrictedApi")
  fun captureWidgetDocumentBytes_widgetsV7Profile_resolvesLightAndDarkThemeFromSingleDocument() =
    runBlocking<Unit> {
      val lastRecordTime = Instant.parse("2026-01-01T00:00:00Z")

      val bytes: ByteArray =
        captureWidgetDocumentBytes(
          context = context,
          state =
            WidgetState.Configured(listOf(WidgetItemState.Active(DataType.WEIGHT, lastRecordTime))),
          profile = RcPlatformProfiles.WIDGETS_V7,
        )

      val lightEvaluation: DocumentEvaluation =
        evaluateDocument(bytes = bytes, now = lastRecordTime + 20.minutes, theme = Theme.LIGHT)
      val darkEvaluation: DocumentEvaluation =
        evaluateDocument(bytes = bytes, now = lastRecordTime + 20.minutes, theme = Theme.DARK)
      val lightPrimary: Int = context.getColor(android.R.color.system_primary_light)
      val darkPrimary: Int = context.getColor(android.R.color.system_primary_dark)
      assertThat(lightEvaluation.renderedTexts).containsExactly("20m")
      assertThat(
          lightEvaluation.bitmap.containsColor(lightPrimary, yRange = 0 until WIDGET_SIZE_PX / 2)
        )
        .isTrue()
      assertThat(
          darkEvaluation.bitmap.containsColor(darkPrimary, yRange = 0 until WIDGET_SIZE_PX / 2)
        )
        .isTrue()
    }

  @Test
  fun captureWidgetDocumentBytes_syncingState_rendersSyncLabelWithoutPeriodicRepaint() =
    runBlocking<Unit> {
      val bytes: ByteArray =
        captureWidgetDocumentBytes(
          context = context,
          state =
            WidgetState.Configured(
              listOf(WidgetItemState.Syncing(DataType.WEIGHT, hasPermissions = true))
            ),
        )

      val evaluation: DocumentEvaluation =
        evaluateDocument(bytes = bytes, now = Instant.parse("2026-01-01T00:00:00Z"))

      assertThat(evaluation.renderedTexts).containsExactly("Sync...")
      assertThat(evaluation.needsRepaintMillis).isLessThan(0)
    }

  @Test
  fun captureWidgetDocumentBytes_unauthorizedState_rendersAuthLabel() =
    runBlocking<Unit> {
      val bytes: ByteArray =
        captureWidgetDocumentBytes(
          context = context,
          state = WidgetState.Configured(listOf(WidgetItemState.Unauthorized(DataType.WEIGHT))),
        )

      val evaluation: DocumentEvaluation =
        evaluateDocument(bytes = bytes, now = Instant.parse("2026-01-01T00:00:00Z"))

      assertThat(evaluation.renderedTexts).containsExactly("Auth")
    }

  @Test
  fun captureWidgetDocumentBytes_noRecordsState_rendersNoneLabel() =
    runBlocking<Unit> {
      val bytes: ByteArray =
        captureWidgetDocumentBytes(
          context = context,
          state = WidgetState.Configured(listOf(WidgetItemState.NoRecords(DataType.WEIGHT))),
        )

      val evaluation: DocumentEvaluation =
        evaluateDocument(bytes = bytes, now = Instant.parse("2026-01-01T00:00:00Z"))

      assertThat(evaluation.renderedTexts).containsExactly("None")
    }

  @Test
  fun captureWidgetDocumentBytes_multipleItems_rendersIndependentStalenessAndTints() =
    runBlocking<Unit> {
      val now = Instant.parse("2026-01-02T12:00:00Z")
      val bytes: ByteArray =
        captureWidgetDocumentBytes(
          context = context,
          state =
            WidgetState.Configured(
              listOf(
                WidgetItemState.Active(DataType.WEIGHT, lastRecordTime = now - 20.minutes),
                WidgetItemState.Active(DataType.STEPS, lastRecordTime = now - 24.hours),
                WidgetItemState.Unauthorized(DataType.SLEEP),
              )
            ),
        )

      val evaluation: DocumentEvaluation = evaluateDocument(bytes = bytes, now = now)

      val primaryColor: Int = context.getColor(android.R.color.system_primary_light)
      val errorColor: Int = context.getColor(android.R.color.system_error_light)
      assertThat(evaluation.renderedTexts).containsExactly("20m", "24h", "Auth").inOrder()
      assertThat(evaluation.bitmap.containsColor(primaryColor, yRange = 0 until WIDGET_SIZE_PX / 2))
        .isTrue()
      assertThat(evaluation.bitmap.containsColor(errorColor, yRange = 0 until WIDGET_SIZE_PX / 2))
        .isTrue()
    }

  @Test
  @TestParameters("{offsetIntoMinute: '0s', expectedRepaintMillis: 60002}")
  @TestParameters("{offsetIntoMinute: '15s', expectedRepaintMillis: 45002}")
  fun captureWidgetDocumentBytes_activeState_schedulesRepaintAlignedToNextMinute(
    offsetIntoMinute: Duration,
    expectedRepaintMillis: Int,
  ) =
    runBlocking<Unit> {
      val lastRecordTime = Instant.parse("2026-01-01T00:00:00Z")
      val bytes: ByteArray =
        captureWidgetDocumentBytes(
          context = context,
          state =
            WidgetState.Configured(listOf(WidgetItemState.Active(DataType.WEIGHT, lastRecordTime))),
        )

      val evaluation: DocumentEvaluation =
        evaluateDocument(bytes = bytes, now = lastRecordTime + 20.minutes + offsetIntoMinute)

      assertThat(evaluation.needsRepaintMillis).isEqualTo(expectedRepaintMillis)
    }

  @Test
  @TestParameters("{staleness: '-5m', expectedText: '-5m'}")
  @TestParameters("{staleness: '0m', expectedText: '0m'}")
  @TestParameters("{staleness: '20m', expectedText: '20m'}")
  @TestParameters("{staleness: '58m', expectedText: '58m'}")
  @TestParameters("{staleness: '59m', expectedText: '59m'}")
  @TestParameters("{staleness: '60m', expectedText: '1h'}")
  @TestParameters("{staleness: '89m', expectedText: '1h'}")
  @TestParameters("{staleness: '20h', expectedText: '20h'}")
  @TestParameters("{staleness: '71h', expectedText: '71h'}")
  @TestParameters("{staleness: '72h', expectedText: '3d'}")
  @TestParameters("{staleness: '95h', expectedText: '3d'}")
  @TestParameters("{staleness: '96h', expectedText: '4d'}")
  @TestParameters("{staleness: '700h', expectedText: '29d'}")
  @TestParameters("{staleness: '8759h', expectedText: '364d'}")
  @TestParameters("{staleness: '8760h', expectedText: '1y'}")
  @TestParameters("{staleness: '17520h', expectedText: '2y'}")
  fun captureWidgetDocumentBytes_singleDocument_updatesTextAcrossElapsedTime(
    staleness: Duration,
    expectedText: String,
  ) =
    runBlocking<Unit> {
      val lastRecordTime = Instant.parse("2026-01-01T00:00:00Z")
      val bytes: ByteArray =
        captureWidgetDocumentBytes(
          context = context,
          state =
            WidgetState.Configured(listOf(WidgetItemState.Active(DataType.WEIGHT, lastRecordTime))),
        )

      val evaluation: DocumentEvaluation =
        evaluateDocument(bytes = bytes, now = lastRecordTime + staleness)

      assertThat(evaluation.renderedTexts).containsExactly(expectedText)
    }

  @Test
  fun captureWidgetDocumentBytes_singleDocument_flipsIconTintAfterStaleThreshold() =
    runBlocking<Unit> {
      val lastRecordTime = Instant.parse("2026-01-01T00:00:00Z")
      val bytes: ByteArray =
        captureWidgetDocumentBytes(
          context = context,
          state =
            WidgetState.Configured(listOf(WidgetItemState.Active(DataType.WEIGHT, lastRecordTime))),
        )

      val atThreshold: DocumentEvaluation =
        evaluateDocument(bytes = bytes, now = lastRecordTime + 20.hours)
      val pastThreshold: DocumentEvaluation =
        evaluateDocument(bytes = bytes, now = lastRecordTime + 20.hours + 1.seconds)

      val primaryColor: Int = context.getColor(android.R.color.system_primary_light)
      val errorColor: Int = context.getColor(android.R.color.system_error_light)
      assertThat(
          atThreshold.bitmap.containsColor(primaryColor, yRange = 0 until WIDGET_SIZE_PX / 2)
        )
        .isTrue()
      assertThat(
          pastThreshold.bitmap.containsColor(errorColor, yRange = 0 until WIDGET_SIZE_PX / 2)
        )
        .isTrue()
    }

  @Test
  @Suppress("RestrictedApi")
  fun captureWidgetDocumentBytes_withOriginPackage_rendersBadgeBitmapOnBothProfiles() =
    runBlocking<Unit> {
      val badgeColour: Int = Color.rgb(0xFC, 0x4C, 0x02)
      shadowOf(context.packageManager)
        .setApplicationIcon("com.example.strava", ColorDrawable(badgeColour))
      val lastRecordTime = Instant.parse("2026-01-01T00:00:00Z")
      val state =
        WidgetState.Configured(
          listOf(
            WidgetItemState.Active(
              dataType = DataType.WEIGHT,
              lastRecordTime = lastRecordTime,
              originPackage = "com.example.strava",
            )
          )
        )

      val v6Bytes: ByteArray =
        captureWidgetDocumentBytes(
          context = context,
          state = state,
          profile = RcPlatformProfiles.WIDGETS_V6,
        )
      val v7Bytes: ByteArray =
        captureWidgetDocumentBytes(
          context = context,
          state = state,
          profile = RcPlatformProfiles.WIDGETS_V7,
        )

      val v6Eval: DocumentEvaluation =
        evaluateDocument(bytes = v6Bytes, now = lastRecordTime + 20.minutes)
      val v7Eval: DocumentEvaluation =
        evaluateDocument(bytes = v7Bytes, now = lastRecordTime + 20.minutes)
      assertThat(v6Eval.bitmap.containsColor(badgeColour, yRange = 0 until WIDGET_SIZE_PX)).isTrue()
      assertThat(v7Eval.bitmap.containsColor(badgeColour, yRange = 0 until WIDGET_SIZE_PX)).isTrue()
    }

  enum class ThemedColourScenario(
    val expectedIconRole: ThemedColourRole,
    val expectedRoles: Set<ThemedColourRole>,
  ) {
    ACTIVE_20M(
      expectedIconRole = ThemedColourRole.PRIMARY,
      expectedRoles =
        setOf(
          ThemedColourRole.SURFACE_CONTAINER,
          ThemedColourRole.ON_SURFACE,
          ThemedColourRole.PRIMARY,
          ThemedColourRole.ERROR,
        ),
    ),
    STALE_24H(
      expectedIconRole = ThemedColourRole.ERROR,
      expectedRoles =
        setOf(
          ThemedColourRole.SURFACE_CONTAINER,
          ThemedColourRole.ON_SURFACE,
          ThemedColourRole.PRIMARY,
          ThemedColourRole.ERROR,
        ),
    ),
    UNAUTHORIZED(
      expectedIconRole = ThemedColourRole.ERROR,
      expectedRoles =
        setOf(
          ThemedColourRole.SURFACE_CONTAINER,
          ThemedColourRole.ON_SURFACE,
          ThemedColourRole.ERROR,
        ),
    ),
    SYNCING(
      expectedIconRole = ThemedColourRole.ON_SURFACE_VARIANT,
      expectedRoles =
        setOf(
          ThemedColourRole.SURFACE_CONTAINER,
          ThemedColourRole.ON_SURFACE,
          ThemedColourRole.ON_SURFACE_VARIANT,
        ),
    );

    internal fun toWidgetState(now: Instant): WidgetState =
      when (this) {
        ACTIVE_20M ->
          WidgetState.Configured(
            listOf(WidgetItemState.Active(DataType.WEIGHT, lastRecordTime = now - 20.minutes))
          )
        STALE_24H ->
          WidgetState.Configured(
            listOf(WidgetItemState.Active(DataType.WEIGHT, lastRecordTime = now - 24.hours))
          )
        UNAUTHORIZED ->
          WidgetState.Configured(listOf(WidgetItemState.Unauthorized(DataType.WEIGHT)))
        SYNCING ->
          WidgetState.Configured(
            listOf(WidgetItemState.Syncing(DataType.WEIGHT, hasPermissions = true))
          )
      }
  }

  enum class ThemedColourRole(
    val lightColourRes: Int,
    val darkColourRes: Int,
    val overrideLight: Int,
    val overrideDark: Int,
  ) {
    SURFACE_CONTAINER(
      lightColourRes = android.R.color.system_surface_container_light,
      darkColourRes = android.R.color.system_surface_container_dark,
      overrideLight = Color.rgb(0xE0, 0xD0, 0xB0),
      overrideDark = Color.rgb(0x33, 0x22, 0x44),
    ),
    ON_SURFACE(
      lightColourRes = android.R.color.system_on_surface_light,
      darkColourRes = android.R.color.system_on_surface_dark,
      overrideLight = Color.rgb(0x11, 0x22, 0x33),
      overrideDark = Color.rgb(0xEE, 0xDD, 0xCC),
    ),
    ON_SURFACE_VARIANT(
      lightColourRes = android.R.color.system_on_surface_variant_light,
      darkColourRes = android.R.color.system_on_surface_variant_dark,
      overrideLight = Color.rgb(0x22, 0x88, 0x44),
      overrideDark = Color.rgb(0x88, 0xEE, 0x99),
    ),
    PRIMARY(
      lightColourRes = android.R.color.system_primary_light,
      darkColourRes = android.R.color.system_primary_dark,
      overrideLight = Color.rgb(0x10, 0x55, 0xCC),
      overrideDark = Color.rgb(0x00, 0xAA, 0xFF),
    ),
    ERROR(
      lightColourRes = android.R.color.system_error_light,
      darkColourRes = android.R.color.system_error_dark,
      overrideLight = Color.rgb(0xDD, 0x22, 0xAA),
      overrideDark = Color.rgb(0x00, 0xFF, 0x00),
    ),
  }

  enum class WidgetProfile {
    V6,
    V7;

    @Suppress("RestrictedApi")
    fun toProfile(): Profile =
      when (this) {
        V6 -> RcPlatformProfiles.WIDGETS_V6
        V7 -> RcPlatformProfiles.WIDGETS_V7
      }
  }

  @Test
  @Suppress("RestrictedApi")
  fun captureWidgetDocumentBytes_widgetsV7_mapsAllThemedColoursAndSwitchesThemesLive(
    @TestParameter scenario: ThemedColourScenario
  ) =
    runBlocking<Unit> {
      val now = Instant.parse("2026-01-02T12:00:00Z")
      val bytes: ByteArray =
        captureWidgetDocumentBytes(
          context = context,
          state = scenario.toWidgetState(now),
          profile = RcPlatformProfiles.WIDGETS_V7,
        )
      val session = DocumentSession(context = context, bytes = bytes, initialNow = now)
      val themedColours: List<ColorTheme> = checkNotNull(session.coreDocument.themedColors)
      applySyntheticThemeSupportOverrides(themedColours)

      val firstDark: DocumentEvaluation = session.paint(Theme.DARK)
      val light: DocumentEvaluation = session.paint(Theme.LIGHT)
      val secondDark: DocumentEvaluation = session.paint(Theme.DARK)

      val iconRole: ThemedColourRole = scenario.expectedIconRole
      val darkCardBg: Int = withCardAlpha(ThemedColourRole.SURFACE_CONTAINER.overrideDark)
      val lightCardBg: Int = withCardAlpha(ThemedColourRole.SURFACE_CONTAINER.overrideLight)
      val fallbackLightIcon: Int = context.getColor(iconRole.lightColourRes)
      val fallbackDarkIcon: Int = context.getColor(iconRole.darkColourRes)
      assertThat(themedColours.map { it.mColorGroupName })
        .containsExactlyElementsIn(List(themedColours.size) { "android" })
      assertThat(themedColours.map { it.mLightModeIndex to it.mDarkModeIndex })
        .containsAtLeastElementsIn(
          scenario.expectedRoles.map { role ->
            AndroidSystemColorMap.lookupIndex(role.lightColourRes) to
              AndroidSystemColorMap.lookupIndex(role.darkColourRes)
          }
        )
      assertThat(
          firstDark.bitmap.containsColor(iconRole.overrideDark, yRange = 0 until WIDGET_SIZE_PX / 2)
        )
        .isTrue()
      assertThat(
          firstDark.bitmap.containsColor(fallbackLightIcon, yRange = 0 until WIDGET_SIZE_PX / 2)
        )
        .isFalse()
      assertThat(
          firstDark.bitmap.containsColor(fallbackDarkIcon, yRange = 0 until WIDGET_SIZE_PX / 2)
        )
        .isFalse()
      assertThat(
          firstDark.bitmap.containsArgbColor(darkCardBg, yRange = 0 until WIDGET_SIZE_PX / 2)
        )
        .isTrue()
      assertThat(
          light.bitmap.containsColor(iconRole.overrideLight, yRange = 0 until WIDGET_SIZE_PX / 2)
        )
        .isTrue()
      assertThat(light.bitmap.containsArgbColor(lightCardBg, yRange = 0 until WIDGET_SIZE_PX / 2))
        .isTrue()
      assertThat(
          secondDark.bitmap.containsColor(
            iconRole.overrideDark,
            yRange = 0 until WIDGET_SIZE_PX / 2,
          )
        )
        .isTrue()
      assertThat(
          secondDark.bitmap.containsArgbColor(darkCardBg, yRange = 0 until WIDGET_SIZE_PX / 2)
        )
        .isTrue()
    }

  @Test
  @Suppress("RestrictedApi")
  fun captureWidgetDocumentBytes_singleDocument_ticksTextAndFlipsIconTintLive(
    @TestParameter widgetProfile: WidgetProfile
  ) =
    runBlocking<Unit> {
      val lastRecordTime = Instant.parse("2026-01-01T00:00:00Z")
      val bytes: ByteArray =
        captureWidgetDocumentBytes(
          context = context,
          state =
            WidgetState.Configured(listOf(WidgetItemState.Active(DataType.WEIGHT, lastRecordTime))),
          profile = widgetProfile.toProfile(),
        )
      val session =
        DocumentSession(context = context, bytes = bytes, initialNow = lastRecordTime + 20.minutes)
      val theme: Int
      val expectedPrimary: Int
      val expectedError: Int
      if (widgetProfile == WidgetProfile.V7) {
        applySyntheticThemeSupportOverrides(checkNotNull(session.coreDocument.themedColors))
        theme = Theme.DARK
        expectedPrimary = ThemedColourRole.PRIMARY.overrideDark
        expectedError = ThemedColourRole.ERROR.overrideDark
      } else {
        theme = Theme.LIGHT
        expectedPrimary = context.getColor(android.R.color.system_primary_light)
        expectedError = context.getColor(android.R.color.system_error_light)
      }

      val at20m: DocumentEvaluation = session.paint(theme)
      session.advanceTo(lastRecordTime + 2.hours)
      session.paint(theme)
      // Allow Component's default 300ms visibility-exit animation to finish before asserting that
      // the minutes label is gone and only the hours label renders.
      session.advanceTo(lastRecordTime + 2.hours + 1.seconds)
      val at2h: DocumentEvaluation = session.paint(theme)
      session.advanceTo(lastRecordTime + 24.hours)
      val at24h: DocumentEvaluation = session.paint(theme)

      assertThat(at20m.renderedTexts).containsExactly("20m")
      assertThat(at20m.bitmap.containsColor(expectedPrimary, yRange = 0 until WIDGET_SIZE_PX / 2))
        .isTrue()
      assertThat(at2h.renderedTexts).containsExactly("2h")
      assertThat(at2h.bitmap.containsColor(expectedPrimary, yRange = 0 until WIDGET_SIZE_PX / 2))
        .isTrue()
      assertThat(at24h.renderedTexts).containsExactly("24h")
      assertThat(at24h.bitmap.containsColor(expectedError, yRange = 0 until WIDGET_SIZE_PX / 2))
        .isTrue()
    }

  private fun parcelRoundTrip(remoteViews: RemoteViews): RemoteViews {
    val parcel: Parcel = Parcel.obtain()
    try {
      remoteViews.writeToParcel(parcel, 0)
      parcel.setDataPosition(0)
      return RemoteViews.CREATOR.createFromParcel(parcel)
    } finally {
      parcel.recycle()
    }
  }

  private fun renderRemoteViewsToBitmap(remoteViews: RemoteViews): Bitmap {
    val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    val container = FrameLayout(activity)
    activity.setContentView(container)
    val view: View = remoteViews.apply(activity, container)
    container.addView(view)
    val spec: Int = MeasureSpec.makeMeasureSpec(WIDGET_SIZE_PX, MeasureSpec.EXACTLY)
    container.measure(spec, spec)
    container.layout(0, 0, WIDGET_SIZE_PX, WIDGET_SIZE_PX)
    val bitmap: Bitmap =
      Bitmap.createBitmap(WIDGET_SIZE_PX, WIDGET_SIZE_PX, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    repeat(3) { container.draw(canvas) }
    bitmap.eraseColor(0)
    container.draw(canvas)
    return bitmap
  }

  private data class DocumentEvaluation(
    val renderedTexts: List<String>,
    val needsRepaintMillis: Int,
    val bitmap: Bitmap,
  )

  @Suppress("RestrictedApi")
  private fun evaluateDocument(
    bytes: ByteArray,
    now: Instant,
    theme: Int = Theme.LIGHT,
  ): DocumentEvaluation =
    DocumentSession(context = context, bytes = bytes, initialNow = now).paint(theme)

  /**
   * Simulates Android's `RemoteComposePlayer` lifecycle on a single [CoreDocument]: initializes
   * under the default `RemoteContext.mPaintTheme` (`Theme.LIGHT`) rather than pre-setting the
   * target theme, then applies the requested `theme` on each `paint()` pass.
   */
  @Suppress("RestrictedApi")
  private class DocumentSession(context: Context, bytes: ByteArray, initialNow: Instant) {
    private val clock = MutableClock(initialNow)
    private val remoteClock = RemoteSystemClock(clock)
    private val bitmap: Bitmap =
      Bitmap.createBitmap(WIDGET_SIZE_PX, WIDGET_SIZE_PX, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(bitmap)
    private val renderedTexts = mutableListOf<String>()
    private val remoteContext =
      RecordingAndroidRemoteContext(
        appContext = context,
        clock = remoteClock,
        canvas = canvas,
        renderedTexts = renderedTexts,
      )
    val coreDocument = CoreDocument(remoteClock)

    init {
      coreDocument.initFromBuffer(RemoteComposeBuffer.fromInputStream(ByteArrayInputStream(bytes)))
      coreDocument.initializeContext(remoteContext)
      coreDocument.applyDataOperations(remoteContext)
      // Mirror RemoteComposePlayer.setDocument() -> ThemeSupport.mapColors(), which populates
      // CoreDocument.mThemeColors so paint(remoteContext, theme) dispatches theme switches.
      coreDocument.themedColors
    }

    fun advanceTo(now: Instant) {
      clock.setInstant(now)
      remoteContext.currentTime = remoteClock.millis()
    }

    fun paint(theme: Int): DocumentEvaluation {
      // Settle multi-stage propagation (ColorTheme / TimeVariables -> expressions -> visibility /
      // text / tint -> layout) before capturing the steady-state frame and repaint delay. Note
      // CoreDocument.needsRepaint() returns the 1-minute heartbeat (~60002 ms) rather than 1 even
      // when needsMeasure() is true, so settle until neither immediate repaint nor relayout is due.
      repeat(5) {
        coreDocument.paint(remoteContext, theme)
        if (coreDocument.needsRepaint() != 1 && !coreDocument.needsMeasure()) {
          // One extra pass lets a freshly-dirtied ComponentVisibilityOperation run in
          // CoreDocument's layout-compute phase if a visibility expression just flipped.
          if (it >= 1) return@repeat
        }
      }
      renderedTexts.clear()
      bitmap.eraseColor(0)
      coreDocument.paint(remoteContext, theme)
      return DocumentEvaluation(
        renderedTexts = renderedTexts.toList(),
        needsRepaintMillis = coreDocument.needsRepaint(),
        bitmap = bitmap.copy(Bitmap.Config.ARGB_8888, false),
      )
    }
  }

  private class MutableClock(private var currentInstant: Instant) : Clock() {
    fun setInstant(instant: Instant) {
      this.currentInstant = instant
    }

    override fun getZone(): ZoneId = ZoneOffset.UTC

    override fun withZone(zone: ZoneId): Clock = this

    override fun instant(): Instant = currentInstant
  }

  // Matches Android 17's ThemeSupport.mapColors(), which mutates mLightMode/mDarkMode on each
  // ColorTheme discovered by CoreDocument.getThemedColors().
  @Suppress("RestrictedApi")
  private fun applySyntheticThemeSupportOverrides(themedColours: List<ColorTheme>) {
    val rolesByPair: Map<Pair<Short, Short>, ThemedColourRole> =
      ThemedColourRole.entries.associateBy { role ->
        AndroidSystemColorMap.lookupIndex(role.lightColourRes) to
          AndroidSystemColorMap.lookupIndex(role.darkColourRes)
      }
    for (colorTheme in themedColours) {
      val role: ThemedColourRole =
        checkNotNull(rolesByPair[colorTheme.mLightModeIndex to colorTheme.mDarkModeIndex]) {
          "Unexpected ColorTheme indices: (${colorTheme.mLightModeIndex}, ${colorTheme.mDarkModeIndex})"
        }
      colorTheme.mLightMode = role.overrideLight
      colorTheme.mDarkMode = role.overrideDark
    }
  }

  @Suppress("RestrictedApi")
  private class RecordingAndroidRemoteContext(
    appContext: Context,
    clock: RemoteSystemClock,
    canvas: Canvas,
    renderedTexts: MutableList<String>,
  ) : AndroidRemoteContext(clock) {
    init {
      setAndroidContext(appContext)
      setDensity(appContext.resources.displayMetrics.density)
      setDocLoadTime()
      setAnimationEnabled(true)
      currentTime = clock.millis()
      useCanvas(canvas)
      mWidth = canvas.width.toFloat()
      mHeight = canvas.height.toFloat()
      mPaintContext = RecordingPaintContext(this, canvas, renderedTexts)
    }
  }

  @Suppress("RestrictedApi")
  private class RecordingPaintContext(
    context: AndroidRemoteContext,
    canvas: Canvas,
    private val renderedTexts: MutableList<String>,
  ) : AndroidPaintContext(context, canvas) {
    private val textByLayout = IdentityHashMap<RcPlatformServices.ComputedTextLayout, String>()

    override fun drawTextRun(
      textId: Int,
      start: Int,
      end: Int,
      contextStart: Int,
      contextEnd: Int,
      x: Float,
      y: Float,
      rtl: Boolean,
    ) {
      getText(textId)?.let(renderedTexts::add)
      super.drawTextRun(textId, start, end, contextStart, contextEnd, x, y, rtl)
    }

    override fun drawComplexText(computedTextLayout: RcPlatformServices.ComputedTextLayout?) {
      if (computedTextLayout != null) {
        textByLayout[computedTextLayout]?.let(renderedTexts::add)
      }
      super.drawComplexText(computedTextLayout)
    }

    override fun layoutComplexText(
      textId: Int,
      start: Int,
      end: Int,
      alignment: Int,
      overflow: Int,
      maxLines: Int,
      maxWidth: Float,
      maxHeight: Float,
      letterSpacing: Float,
      lineHeightAdd: Float,
      lineHeightMultiplier: Float,
      lineBreakStrategy: Int,
      hyphenationFrequency: Int,
      justificationMode: Int,
      useUnderline: Boolean,
      strikethrough: Boolean,
      flags: Int,
    ): RcPlatformServices.ComputedTextLayout? {
      val layout: RcPlatformServices.ComputedTextLayout? =
        super.layoutComplexText(
          textId,
          start,
          end,
          alignment,
          overflow,
          maxLines,
          maxWidth,
          maxHeight,
          letterSpacing,
          lineHeightAdd,
          lineHeightMultiplier,
          lineBreakStrategy,
          hyphenationFrequency,
          justificationMode,
          useUnderline,
          strikethrough,
          flags,
        )
      if (layout != null) {
        getText(textId)?.let { text -> textByLayout[layout] = text }
      }
      return layout
    }
  }

  private companion object {
    const val WIDGET_SIZE_PX = 200
    const val CARD_BACKGROUND_ALPHA = 0.8f

    fun withCardAlpha(rgbColor: Int): Int {
      val alpha: Int = (CARD_BACKGROUND_ALPHA * 255f).roundToInt()
      return Color.argb(alpha, Color.red(rgbColor), Color.green(rgbColor), Color.blue(rgbColor))
    }

    fun Bitmap.containsColor(targetColor: Int, yRange: IntRange): Boolean {
      for (y in yRange) {
        for (x in 0 until width) {
          if (pixelsMatchRgb(getPixel(x, y), targetColor)) {
            return true
          }
        }
      }
      return false
    }

    fun Bitmap.containsArgbColor(targetColor: Int, yRange: IntRange): Boolean {
      for (y in yRange) {
        for (x in 0 until width) {
          if (pixelsMatchArgb(getPixel(x, y), targetColor)) {
            return true
          }
        }
      }
      return false
    }

    fun pixelsMatchRgb(pixel: Int, targetColor: Int): Boolean {
      if ((pixel ushr 24) < 0xF0) {
        return false
      }
      val dr: Int = abs(((pixel shr 16) and 0xFF) - ((targetColor shr 16) and 0xFF))
      val dg: Int = abs(((pixel shr 8) and 0xFF) - ((targetColor shr 8) and 0xFF))
      val db: Int = abs((pixel and 0xFF) - (targetColor and 0xFF))
      return dr <= 2 && dg <= 2 && db <= 2
    }

    fun pixelsMatchArgb(pixel: Int, targetColor: Int): Boolean {
      val da: Int = abs(((pixel ushr 24) and 0xFF) - ((targetColor ushr 24) and 0xFF))
      val dr: Int = abs(((pixel shr 16) and 0xFF) - ((targetColor shr 16) and 0xFF))
      val dg: Int = abs(((pixel shr 8) and 0xFF) - ((targetColor shr 8) and 0xFF))
      val db: Int = abs((pixel and 0xFF) - (targetColor and 0xFF))
      return da <= 2 && dr <= 2 && dg <= 2 && db <= 2
    }
  }
}
