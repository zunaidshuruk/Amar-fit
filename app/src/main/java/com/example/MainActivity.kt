package com.example

import android.content.Context
import com.example.presentation.common.bottomBarSafePadding
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.*
import coil.compose.AsyncImage
import com.example.presentation.auth.AuthScreen
import com.example.presentation.badges.BadgeGalleryScreen
import com.example.presentation.fitness.FitnessScreen
import com.example.presentation.foodlog.FoodLogScreen
import com.example.presentation.health.HealthScreen
import com.example.presentation.lifestyle.LifestyleScreen
import com.example.presentation.mealplan.DietChartScreen
import com.example.presentation.mealplan.MealPlanScreen
import com.example.presentation.metrics.GlucoseHistoricalEntryScreen
import com.example.presentation.metrics.GlucoseLogScreen
import com.example.presentation.metrics.WeightLogScreen
import com.example.presentation.notifications.NotificationHelper
import com.example.presentation.nutrition.NutritionScreen
import com.example.presentation.offlineai.OfflineAiScreen
import com.example.presentation.onboarding.OnboardingScreen
import com.example.presentation.recipe.RecipeScreen
import com.example.presentation.scanner.ScannerScreen
import com.example.presentation.settings.AboutScreen
import com.example.presentation.settings.HealthGoalsScreen
import com.example.presentation.settings.LegalDocumentScreen
import com.example.presentation.settings.SettingsScreen
import com.example.presentation.social.DirectMessageScreen
import com.example.presentation.social.FriendsScreen
import com.example.presentation.social.LeaderboardScreen
import com.example.presentation.sleep.SleepScreen
import com.example.presentation.today.TodayScreen
import com.example.presentation.viewmodel.ShasthoViewModel
import com.example.presentation.workout.ExerciseLibraryScreen
import com.example.data.health.HealthConnectManager
import com.example.ui.theme.*
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.rememberMultiplePermissionsState
import kotlinx.coroutines.launch
import com.example.presentation.navigation.NavTabs
import com.example.presentation.navigation.MoreSheet
import com.example.presentation.navigation.CustomizeNavScreen
import com.example.presentation.navigation.navigateToTab
import com.example.presentation.mindbody.MindBodyScreen

val LocalNavController = androidx.compose.runtime.staticCompositionLocalOf<NavHostController?> { null }

sealed class TabScreen(val route: String, val label: String, val icon: ImageVector) {
    object Today : TabScreen("today", "Today", Icons.Rounded.Home)
    object Fitness : TabScreen("fitness", "Fitness", Icons.Rounded.FitnessCenter)
    object Nutrition : TabScreen("nutrition", "Nutrition", Icons.Rounded.RestaurantMenu)
    object Sleep : TabScreen("sleep", "Sleep", Icons.Rounded.Bedtime)
    object Health : TabScreen("health", "Health", Icons.Rounded.Favorite)
    object MindBody : TabScreen("mind_body", "Mind & Body", Icons.Rounded.SelfImprovement)
    object Cycle : TabScreen("cycle", "Cycle", Icons.Rounded.CalendarMonth)
    object Friends : TabScreen("friends", "Friends", Icons.Rounded.People)
    object Settings : TabScreen("settings", "Settings", Icons.Rounded.Settings)
}

val bottomTabs = listOf(
    TabScreen.Today,
    TabScreen.Fitness,
    TabScreen.Nutrition,
    TabScreen.Sleep,
    TabScreen.Health
)

val chooseableTabs = listOf(
    TabScreen.Fitness,
    TabScreen.Nutrition,
    TabScreen.Sleep,
    TabScreen.Health,
    TabScreen.MindBody,
    TabScreen.Cycle,
    TabScreen.Friends,
    TabScreen.Settings
)

fun tabForRoute(route: String): TabScreen? = chooseableTabs.firstOrNull { it.route == route }

class MainActivity : ComponentActivity() {
  private val viewModel: ShasthoViewModel by viewModels()
  private val subscriptionViewModel: com.example.presentation.subscription.SubscriptionViewModel by viewModels()
  private var pendingNavigationRoute by mutableStateOf<String?>(null)

  override fun onResume() {
    super.onResume()
    // ask Google Play which plan is active, so a purchase, renewal or cancellation applies by itself
    subscriptionViewModel.refreshEntitlements()
  }

  @OptIn(ExperimentalPermissionsApi::class, ExperimentalMaterial3Api::class)
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    pendingNavigationRoute = intent.getStringExtra("NAVIGATE_TO")?.takeIf { NavTabs.isAllowedNotificationRoute(it) }
    
    NotificationHelper.createNotificationChannel(this)

    // ads consent (Google's consent form where one is required); ads load only after this allows them
    com.example.data.subscription.AdConsentManager.gather(this)

    // downloaded update APKs (about 105 MB each) are deleted as soon as that update is installed (also done right after an update by BootReceiver)
    if (BuildConfig.ENABLE_SELF_UPDATE) {
        val appContextForCleanup = applicationContext
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            com.example.data.repository.UpdateChecker.cleanUpOldApks(appContextForCleanup, BuildConfig.VERSION_CODE)
        }
    }

    com.google.firebase.messaging.FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
        if (task.isSuccessful) {
            task.result?.let { token ->
                com.example.data.repository.FirebaseManager.updateFcmToken(token)
            }
        }
    }

    // start in the colors the person chose, before the profile has loaded (no flash of the default palette)
    com.example.ui.theme.AppPalette.current = com.example.ui.theme.ThemePalettes.byId(com.example.ui.theme.ThemeCache.load(this))

    enableEdgeToEdge()
    setContent {
      val userProfile by viewModel.userProfile.collectAsState()
      val cycleAvailable by viewModel.cycleAvailable.collectAsState()
      val isDark = true
      // the chosen palette; until the profile has loaded, the one remembered on this phone
      val cachedPalette = androidx.compose.runtime.remember { com.example.ui.theme.ThemePalettes.byId(com.example.ui.theme.ThemeCache.load(this@MainActivity)) }
      val palette = userProfile?.let { com.example.ui.theme.ThemePalettes.byId(it.themeId) } ?: cachedPalette
      MyApplicationTheme(darkTheme = true, palette = palette) {
        val permissionState = rememberMultiplePermissionsState(
            permissions = listOf(
                android.Manifest.permission.POST_NOTIFICATIONS,
                android.Manifest.permission.ACTIVITY_RECOGNITION
            )
        )
        LaunchedEffect(Unit) {
            permissionState.launchMultiplePermissionRequest()
        }
        
        // Arm every reminder from the saved notification settings (and again whenever they change).
        LaunchedEffect(userProfile?.notificationPrefsJson) {
            if (userProfile != null) {
                com.example.presentation.notifications.ReminderScheduler.rescheduleAll(
                    this@MainActivity,
                    com.example.data.notifications.NotificationPrefsCodec.decode(userProfile?.notificationPrefsJson)
                )
            }
        }

        val navController = rememberNavController()
        var sessionChecked by remember { mutableStateOf(false) }
        var initialRoute by remember { mutableStateOf("splash") }

        LaunchedEffect(Unit) {
            val currentUser = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser
            if (currentUser == null) {
                viewModel.logout {}
                initialRoute = "auth"
                sessionChecked = true
            } else {
                viewModel.syncDataOnLogin { hasValidProfile ->
                    initialRoute = if (!hasValidProfile) {
                        "onboarding"
                    } else {
                        val profile = viewModel.userProfile.value
                        if (profile != null && com.example.data.model.LegalContent.needsConsent(profile.hasAcceptedPrivacyPolicy, profile.acceptedPolicyVersion)) "privacy_consent" else TabScreen.Today.route
                    }
                    sessionChecked = true
                }
            }
        }

        if (!sessionChecked) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
            }
        } else {
            val currentRoute = navController.currentBackStackEntryAsState().value?.destination?.route
            val activeTabs = listOf(TabScreen.Today) + NavTabs.parse(userProfile?.navTabs, cycleAvailable).mapNotNull { tabForRoute(it) }.take(3)
            val showBottomBar = NavTabs.isTabRoute(currentRoute)
            val showTopBar = NavTabs.showsTopBar(currentRoute)
            var showMoreSheet by remember { mutableStateOf(false) }

            LaunchedEffect(pendingNavigationRoute, sessionChecked) {
                val route = pendingNavigationRoute
                if (sessionChecked && route != null) {
                    if (NavTabs.isTabRoute(route)) navigateToTab(navController, route) else navController.navigate(route)
                    pendingNavigationRoute = null
                }
            }

            val overlayHost = androidx.compose.runtime.remember { com.example.presentation.common.OverlayHostState() }
            androidx.compose.runtime.CompositionLocalProvider(com.example.presentation.common.LocalOverlayHost provides overlayHost) {
              Box(modifier = Modifier.fillMaxSize()) {
            Scaffold(
              modifier = Modifier.fillMaxSize(),
              containerColor = MaterialTheme.colorScheme.background,
              contentWindowInsets = com.example.presentation.common.systemBarsWithFloor(),
              floatingActionButton = {
                  if (NavTabs.showsAssistantButton(currentRoute)) {
                      SmallFloatingActionButton(
                          onClick = { navController.navigate("universal_assistant") },
                          containerColor = MaterialTheme.colorScheme.primary,
                          contentColor = MaterialTheme.colorScheme.onPrimary
                      ) {
                          Icon(Icons.Default.Chat, contentDescription = "AI Assistant")
                      }
                  }
              },
              topBar = {
                  if (showTopBar) {
                      TopAppBar(
                          title = { 
                              val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
                              val greeting = when (hour) {
                                  in 0..11 -> "Good Morning"
                                  12 -> "Good Noon"
                                  in 13..16 -> "Good Afternoon"
                                  in 17..20 -> "Good Evening"
                                  else -> "Good Night"
                              }
                              val name = (userProfile?.name ?: "Guest").trim().split(" ").firstOrNull { it.isNotBlank() } ?: "Guest"
                              Column {
                                  Text(text = "HEALTH & DIET", fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary, letterSpacing = 1.sp)
                                  Text(
                                      text = "$greeting, $name",
                                      fontSize = 18.sp,
                                      fontWeight = FontWeight.Bold,
                                      color = MaterialTheme.colorScheme.onBackground,
                                      maxLines = 1,
                                      overflow = TextOverflow.Ellipsis
                                  )
                              }
                          },
                          actions = {
                              Box(
                                  modifier = Modifier
                                      .padding(end = 10.dp)
                                      .size(48.dp)
                                      .clip(CircleShape)
                                      .clickable { navController.navigate("profile") },
                                  contentAlignment = Alignment.Center
                              ) {
                                  Box(
                                      modifier = Modifier
                                          .size(36.dp)
                                          .clip(CircleShape)
                                          .background(MaterialTheme.colorScheme.surfaceVariant)
                                          .border(2.dp, MaterialTheme.colorScheme.outline, CircleShape)
                                          .shadow(2.dp, CircleShape),
                                      contentAlignment = Alignment.Center
                                  ) {
                                      val avatarUri = userProfile?.profilePictureUri
                                      val decodedBitmap = remember(avatarUri) {
                                          if (!avatarUri.isNullOrEmpty() && !avatarUri.startsWith("http") && !avatarUri.startsWith("content://")) {
                                              try {
                                                  val decodedBytes = android.util.Base64.decode(avatarUri, android.util.Base64.DEFAULT)
                                                  android.graphics.BitmapFactory.decodeByteArray(decodedBytes, 0, decodedBytes.size)?.asImageBitmap()
                                              } catch (_: Exception) {
                                                  null
                                              }
                                          } else {
                                              null
                                          }
                                      }
                                      if (!avatarUri.isNullOrEmpty()) {
                                          if (decodedBitmap != null) {
                                              Image(
                                                  bitmap = decodedBitmap,
                                                  contentDescription = "Profile Picture",
                                                  modifier = Modifier.fillMaxSize(),
                                                  contentScale = androidx.compose.ui.layout.ContentScale.Crop
                                              )
                                          } else {
                                              AsyncImage(
                                                  model = avatarUri,
                                                  contentDescription = "Profile Picture",
                                                  modifier = Modifier.fillMaxSize(),
                                                  contentScale = androidx.compose.ui.layout.ContentScale.Crop
                                              )
                                          }
                                      } else {
                                          val initial = userProfile?.name?.firstOrNull()?.toString() ?: "G"
                                          Text(
                                              text = initial,
                                              fontWeight = FontWeight.Bold,
                                              color = MaterialTheme.colorScheme.primary,
                                              fontSize = 14.sp
                                          )
                                      }
                                  }
                              }
                          },
                          colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
                      )
                  }
              },
              bottomBar = {
                if (showBottomBar) {
                  val compact = com.example.presentation.common.isCompactHeight()
                  Box(
                    modifier = Modifier
                      .fillMaxWidth()
                      // keeps the bar clear of the system navigation bar: gesture pill, three buttons, or buttons at the side
                      .bottomBarSafePadding()
                      .padding(horizontal = 16.dp, vertical = if (compact) 4.dp else 12.dp)
                  ) {
                    Row(
                      modifier = Modifier
                        .fillMaxWidth()
                        .shadow(elevation = 16.dp, shape = RoundedCornerShape(28.dp), clip = false)
                        .clip(RoundedCornerShape(28.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(28.dp))
                        .padding(horizontal = 4.dp, vertical = if (compact) 4.dp else 8.dp),
                      horizontalArrangement = Arrangement.SpaceBetween,
                      verticalAlignment = Alignment.CenterVertically
                    ) {
                      activeTabs.forEach { tab ->
                          val isSelected = currentRoute == tab.route
                          val color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                          val pillColor = if (isSelected) (MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)) else Color.Transparent
                          Column(
                              horizontalAlignment = Alignment.CenterHorizontally,
                              verticalArrangement = Arrangement.spacedBy(2.dp),
                              modifier = Modifier
                                  .weight(1f)
                                  .clip(RoundedCornerShape(16.dp))
                                  .clickable { navigateToTab(navController, tab.route) }
                                  .background(pillColor)
                                  .padding(vertical = if (compact) 4.dp else 8.dp)
                          ) {
                              Icon(imageVector = tab.icon, contentDescription = tab.label, tint = color, modifier = Modifier.size(20.dp))
                              Text(
                                  text = tab.label,
                                  fontSize = 10.sp,
                                  letterSpacing = 0.sp,
                                  fontWeight = FontWeight.Bold,
                                  color = color,
                                  textAlign = TextAlign.Center,
                                  maxLines = 1,
                                  softWrap = false,
                                  overflow = TextOverflow.Ellipsis,
                                  modifier = Modifier.fillMaxWidth()
                              )
                          }
                      }
                      
                      val isMoreSelected = chooseableTabs.any { it.route == currentRoute } && activeTabs.none { it.route == currentRoute }
                      val moreColor = if (isMoreSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                      val morePillColor = if (isMoreSelected) (MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)) else Color.Transparent
                      
                      Column(
                          horizontalAlignment = Alignment.CenterHorizontally,
                          verticalArrangement = Arrangement.spacedBy(2.dp),
                          modifier = Modifier
                              .weight(1f)
                              .clip(RoundedCornerShape(16.dp))
                              .clickable { showMoreSheet = true }
                              .background(morePillColor)
                              .padding(vertical = if (compact) 4.dp else 8.dp)
                      ) {
                          Icon(imageVector = Icons.Rounded.MoreHoriz, contentDescription = "More", tint = moreColor, modifier = Modifier.size(20.dp))
                          Text(
                              text = "More",
                              fontSize = 10.sp,
                              letterSpacing = 0.sp,
                              fontWeight = FontWeight.Bold,
                              color = moreColor,
                              textAlign = TextAlign.Center,
                              maxLines = 1,
                              softWrap = false,
                              overflow = TextOverflow.Ellipsis,
                              modifier = Modifier.fillMaxWidth()
                          )
                      }
                    }
                  }
                }
              }
            ) { innerPadding ->
              val context = androidx.compose.ui.platform.LocalContext.current
              val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current

              DisposableEffect(lifecycleOwner) {
                val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                  if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                    viewModel.refreshToday()
                    viewModel.syncFromCloud()
                    viewModel.runDailyNutritionGapCheck(context)
                    viewModel.maybeNudgeHealthConnect(context)
                    viewModel.syncWithHealthConnect(context, showRefreshIndicator = false)
                  }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose {
                  lifecycleOwner.lifecycle.removeObserver(observer)
                }
              }
              
              LaunchedEffect(Unit) {
                while(true) {
                  kotlinx.coroutines.delay(15_000)
                  viewModel.syncWithHealthConnect(context, showRefreshIndicator = false)
                }
              }

              CompositionLocalProvider(LocalNavController provides navController) {
                NavHost(
                  navController = navController,
                  startDestination = initialRoute,
                  modifier = Modifier.padding(innerPadding).consumeWindowInsets(innerPadding).imePadding()
                ) {
                  composable("auth") {
                    AuthScreen(
                      onNavigateToOnboarding = {
                        navController.navigate("onboarding") { popUpTo("auth") { inclusive = true } }
                      },
                      onNavigateToDashboard = {
                        navController.navigate(TabScreen.Today.route) { popUpTo("auth") { inclusive = true } }
                      }
                    )
                  }
                  composable("onboarding") {
                    OnboardingScreen(viewModel = viewModel, onComplete = {
                      navController.navigate(TabScreen.Today.route) { popUpTo("onboarding") { inclusive = true } }
                    })
                  }
                  
                  // MAIN TABS
                  composable(TabScreen.Today.route) { TodayScreen(viewModel, navController, subscriptionViewModel) }
                  composable(TabScreen.Fitness.route) { FitnessScreen(viewModel) }
                  composable(TabScreen.Nutrition.route) { NutritionScreen(viewModel, navController) }
                  composable(TabScreen.Sleep.route) { SleepScreen(viewModel, navController) }
                  composable(TabScreen.Health.route) { HealthScreen(viewModel, navController) }
                  composable(TabScreen.MindBody.route) { MindBodyScreen(viewModel) }
                  
                  // SUB-DESTINATIONS
                  composable("dietplan") { DietChartScreen(viewModel = viewModel, onNavigateBack = { navController.popBackStack() }) }
                  composable("lifestyle") { LifestyleScreen(viewModel = viewModel, onNavigateBack = { navController.popBackStack() }) }
                  composable("mealplan") { MealPlanScreen(onNavigateBack = { navController.popBackStack() }) }
                  composable("glucoselog") { GlucoseLogScreen(viewModel = viewModel, onNavigateBack = { navController.popBackStack() }, onNavigateToHistoricalEntry = { navController.navigate("glucose_historical_entry") }) }
                  composable("glucose_historical_entry") { GlucoseHistoricalEntryScreen(viewModel = viewModel, onNavigateBack = { navController.popBackStack() }) }
                  composable("weightlog") { WeightLogScreen(viewModel = viewModel, onNavigateBack = { navController.popBackStack() }) }
                  composable("badges") { BadgeGalleryScreen(viewModel = viewModel, onNavigateBack = { navController.popBackStack() }) }
                  composable("recipe") { RecipeScreen(viewModel = viewModel, onNavigateBack = { navController.popBackStack() }) }
                  composable("foodlog") { FoodLogScreen(viewModel = viewModel, navController = navController, onNavigateToScanner = { navController.navigate("scanner") }, onNavigateBack = { navController.popBackStack() }) }
                  composable("profile") { com.example.presentation.profile.ProfileScreen(viewModel = viewModel, onNavigateBack = { navController.popBackStack() }, onOpenSettings = { navController.navigate("settings") }, onOpenHealthGoals = { navController.navigate("health_goals") }) }
                  composable("settings") { SettingsScreen(viewModel = viewModel, onNavigateToAppearance = { navController.navigate("appearance") }, onNavigateBack = { navController.popBackStack() }, onLogout = { navController.navigate("auth") { popUpTo(0) { inclusive = true } } }, onNavigateToHealthGoals = { navController.navigate("health_goals") }, onNavigateToFriends = { navController.navigate("friends") }, onNavigateToAbout = { navController.navigate("about") }, onOpenProfile = { navController.navigate("profile") }, onNavigateToCustomizeNav = { navController.navigate("customize_nav") }, onNavigateToNotifications = { navController.navigate("notification_settings") }, subscriptionViewModel = subscriptionViewModel, onNavigateToSubscription = { navController.navigate("subscription") }, onNavigateToAdminSubscriptions = { navController.navigate("admin_subscriptions") }) }
                  composable("subscription") {
                      com.example.presentation.subscription.SubscriptionScreen(
                          subscriptionViewModel = subscriptionViewModel,
                          onNavigateBack = { navController.popBackStack() },
                          onOpenAdminPanel = { navController.navigate("admin_subscriptions") }
                      )
                  }
                  composable("admin_subscriptions") {
                      com.example.presentation.subscription.AdminSubscriptionsScreen(
                          subscriptionViewModel = subscriptionViewModel,
                          onNavigateBack = { navController.popBackStack() }
                      )
                  }
                  composable("privacy_consent") {
                      com.example.presentation.auth.ConsentGateScreen(
                          onAccept = {
                              viewModel.acceptPrivacyPolicy()
                              navController.navigate(TabScreen.Today.route) {
                                  popUpTo("privacy_consent") { inclusive = true }
                              }
                          },
                          onDecline = {
                              viewModel.logout {
                                  navController.navigate("auth") {
                                      popUpTo(0) { inclusive = true }
                                  }
                              }
                          }
                      )
                  }
                  composable("about") {
                      AboutScreen(
                          onNavigateBack = { navController.popBackStack() },
                          onNavigateToPrivacyPolicy = { navController.navigate("privacy_policy") },
                          onNavigateToTerms = { navController.navigate("terms_of_service") }
                      )
                  }
                  composable("privacy_policy") {
                      LegalDocumentScreen(title = "Privacy Policy", content = com.example.data.model.LegalContent.PRIVACY_POLICY, onNavigateBack = { navController.popBackStack() })
                  }
                  composable("terms_of_service") {
                      LegalDocumentScreen(title = "Terms of Service", content = com.example.data.model.LegalContent.TERMS_OF_SERVICE, onNavigateBack = { navController.popBackStack() })
                  }
                  composable("appearance") {
                      com.example.presentation.settings.AppearanceScreen(
                          viewModel = viewModel,
                          onNavigateBack = { navController.popBackStack() }
                      )
                  }
                  composable("health_goals") { HealthGoalsScreen(viewModel = viewModel, onNavigateBack = { navController.popBackStack() }) }
                  composable("friends") { FriendsScreen(viewModel = viewModel, onNavigateBack = { navController.popBackStack() }, onNavigateToLeaderboard = { navController.navigate("leaderboard") }, onNavigateToDm = { pairId, name -> navController.navigate(com.example.presentation.navigation.NavTabs.dmRoute(pairId, name)) }) }
                  composable(
                      route = "universal_assistant?starter={starter}&fresh={fresh}",
                      arguments = listOf(
                          androidx.navigation.navArgument("starter") {
                              type = androidx.navigation.NavType.StringType
                              nullable = true
                              defaultValue = null
                          },
                          androidx.navigation.navArgument("fresh") {
                              type = androidx.navigation.NavType.BoolType
                              defaultValue = false
                          }
                      )
                  ) { backStackEntry ->
                      com.example.presentation.assistant.UniversalAssistantScreen(
                          viewModel = viewModel,
                          onNavigateBack = { navController.popBackStack() },
                          starter = backStackEntry.arguments?.getString("starter"),
                          fresh = backStackEntry.arguments?.getBoolean("fresh") ?: false,
                          subscriptionViewModel = subscriptionViewModel,
                          onNavigateToSubscription = { navController.navigate("subscription") }
                      )
                  }
                  composable("health_correlations") { com.example.presentation.correlations.HealthCorrelationsScreen(viewModel = viewModel, onNavigateBack = { navController.popBackStack() }) }
                  composable(
                      "dm/{pairId}/{friendName}",
                      arguments = listOf(
                          androidx.navigation.navArgument("pairId") { type = androidx.navigation.NavType.StringType },
                          androidx.navigation.navArgument("friendName") { type = androidx.navigation.NavType.StringType }
                      )
                  ) { backStackEntry ->
                      val pairId = backStackEntry.arguments?.getString("pairId") ?: ""
                      val friendName = backStackEntry.arguments?.getString("friendName") ?: "Friend"
                      DirectMessageScreen(viewModel = viewModel, pairId = pairId, friendName = friendName, onNavigateBack = { navController.popBackStack() })
                  }
                  composable("leaderboard") { LeaderboardScreen(viewModel = viewModel, onNavigateBack = { navController.popBackStack() }) }
                  composable("scanner") { ScannerScreen(viewModel = viewModel, onNavigateBack = { navController.popBackStack() }, onNavigateToFoodChat = { navController.navigate("universal_assistant?fresh=true") }) }
                  composable("medical_records") { com.example.presentation.health.MedicalRecordsScreen(viewModel = viewModel, onNavigateBack = { navController.popBackStack() }) }
                  composable("exercise_library") { ExerciseLibraryScreen(viewModel = viewModel, onNavigateBack = { navController.popBackStack() }) }
                  composable("mindfulness_timer") { com.example.presentation.mindfulness.MindfulnessTimerScreen(viewModel = viewModel, onNavigateBack = { navController.popBackStack() }) }
                  composable("edit_focus") { com.example.presentation.today.EditFocusScreen(viewModel = viewModel, onNavigateBack = { navController.popBackStack() }) }
                  composable("notification_settings") {
                      val notificationPrefs by viewModel.notificationPrefs.collectAsState()
                      // everything on the screen except the master switch is locked while the master switch is off
                      androidx.compose.runtime.CompositionLocalProvider(
                          com.example.presentation.notifications.LocalControlsEnabled provides notificationPrefs.masterEnabled
                      ) {
                          com.example.presentation.notifications.NotificationSettingsScreen(
                              viewModel = viewModel,
                              onNavigateBack = { navController.popBackStack() },
                              onOpenHealthGoals = { navController.navigate("health_goals") },
                              onOpenMedicineHistory = { navController.navigate("medicine_history") }
                          )
                      }
                  }
                  composable("medicine_history") {
                      com.example.presentation.notifications.MedicineHistoryScreen(
                          viewModel = viewModel,
                          onNavigateBack = { navController.popBackStack() }
                      )
                  }
                  composable("cycle") {
                      com.example.presentation.cycle.CycleScreen(
                          viewModel = viewModel,
                          onOpenSettings = { navController.navigate("cycle_settings") }
                      )
                  }
                  composable("cycle_settings") {
                      com.example.presentation.cycle.CycleSettingsScreen(
                          viewModel = viewModel,
                          onNavigateBack = { navController.popBackStack() },
                          onOpenNotifications = { navController.navigate("notification_settings") },
                          onTurnedOff = { navController.popBackStack() }
                      )
                  }
                  composable("customize_nav") { CustomizeNavScreen(viewModel = viewModel, onNavigateBack = { navController.popBackStack() }) }
                  composable("offline_ai") {
                      OfflineAiScreen(
                          onNavigateBack = { navController.popBackStack() },
                          subscriptionViewModel = subscriptionViewModel,
                          onNavigateToSubscription = { navController.navigate("subscription") }
                      )
                  }
                  composable(
                      route = "metric_detail/{metricKey}",
                      arguments = listOf(androidx.navigation.navArgument("metricKey") { type = androidx.navigation.NavType.StringType })
                  ) { backStackEntry ->
                      val key = backStackEntry.arguments?.getString("metricKey") ?: ""
                      com.example.presentation.health.MetricDetailScreen(viewModel = viewModel, metricKey = key, onNavigateBack = { navController.popBackStack() })
                  }
                }
              }
            }
                // full-screen editors (Add exercise, plan editors, the assistant, policy viewers, the QR scanner) are drawn here, inside the main window
                com.example.presentation.common.OverlayLayer(overlayHost)
              }
            }

            if (showMoreSheet) {
                val hiddenTabs = chooseableTabs.filter { it.route !in activeTabs.map { t -> t.route } && (cycleAvailable || it.route != "cycle") }
                MoreSheet(
                    hiddenTabs = hiddenTabs,
                    onOpenTab = { route ->
                        showMoreSheet = false
                        navigateToTab(navController, route)
                    },
                    onOpenShortcut = { route ->
                        showMoreSheet = false
                        if (route == "quick_log") {
                            // the log sheet lives on the Today screen: go there and ask it to open
                            viewModel.requestOpenLogSheet()
                            navigateToTab(navController, TabScreen.Today.route)
                        } else {
                            navController.navigate(route)
                        }
                    },
                    onCustomize = {
                        showMoreSheet = false
                        navController.navigate("customize_nav")
                    },
                    onDismiss = { showMoreSheet = false }
                )
            }
        }
      }
    }
  }

  override fun onNewIntent(intent: Intent) {
      super.onNewIntent(intent)
      setIntent(intent)
      pendingNavigationRoute = intent.getStringExtra("NAVIGATE_TO")?.takeIf { NavTabs.isAllowedNotificationRoute(it) }
  }
}
