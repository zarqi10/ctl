package com.touchbridge.app

import android.app.Application
import com.touchbridge.app.data.local.PreferencesManager
import com.touchbridge.app.data.local.TouchBridgeDatabase
import com.touchbridge.app.data.repository.ProfileRepository
import com.touchbridge.app.engine.ControllerEngine
import com.touchbridge.app.engine.MappingEngine
import com.touchbridge.app.games.GameManager
import com.touchbridge.app.injection.BackendManager
import com.touchbridge.app.model.BackendType
import com.touchbridge.app.model.GameProfile
import com.touchbridge.app.model.PlayMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class TouchBridgeApp : Application() {

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    lateinit var database: TouchBridgeDatabase
        private set
    lateinit var preferencesManager: PreferencesManager
        private set
    lateinit var profileRepository: ProfileRepository
        private set
    lateinit var controllerEngine: ControllerEngine
        private set
    lateinit var mappingEngine: MappingEngine
        private set
    lateinit var backendManager: BackendManager
        private set
    lateinit var gameManager: GameManager
        private set

    private val _activePlayMode = MutableStateFlow(PlayMode.ATTACK)
    val activePlayMode: StateFlow<PlayMode> = _activePlayMode.asStateFlow()

    private val _isMappingPaused = MutableStateFlow(false)
    val isMappingPaused: StateFlow<Boolean> = _isMappingPaused.asStateFlow()

    private val _activeGamePackage = MutableStateFlow("")
    val activeGamePackage: StateFlow<String> = _activeGamePackage.asStateFlow()

    private val _activeProfile = MutableStateFlow<GameProfile?>(null)
    val activeProfile: StateFlow<GameProfile?> = _activeProfile.asStateFlow()

    @Volatile
    private var preferredBackend: BackendType = BackendType.SHIZUKU_PRIVILEGED

    override fun onCreate() {
        super.onCreate()
        database = TouchBridgeDatabase.getInstance(this)
        preferencesManager = PreferencesManager(this)
        profileRepository = ProfileRepository(database)
        controllerEngine = ControllerEngine(this)
        mappingEngine = MappingEngine()
        backendManager = BackendManager(this)
        gameManager = GameManager(this)

        controllerEngine.start()
        wireEngineCallbacks()

        appScope.launch {
            val apps = gameManager.loadInstalledApps()
            val fcPkg = apps.firstOrNull { it.isLikelyFcMobile }?.packageName.orEmpty()
            profileRepository.ensureSeeded(fcPkg)

            combine(
                preferencesManager.preferencesFlow,
                profileRepository.observeProfiles()
            ) { prefs, allProfiles ->
                prefs to allProfiles
            }.collect { (prefs, allProfiles) ->
                _activePlayMode.value = prefs.activePlayMode
                _isMappingPaused.value = prefs.mappingPaused
                preferredBackend = prefs.preferredBackend
                _activeGamePackage.value = prefs.selectedGamePackage.ifBlank { fcPkg }
                _activeProfile.value = allProfiles.firstOrNull { it.id == prefs.selectedProfileId }
                    ?: allProfiles.firstOrNull()
            }
        }
    }

    private fun wireEngineCallbacks() {
        controllerEngine.onKeyEventCallback = { keyCode, isDown, pressedKeys ->
            val profile = _activeProfile.value
            if (profile != null && !_isMappingPaused.value) {
                val commands = if (isDown) {
                    mappingEngine.onKeyDown(keyCode, pressedKeys, profile, _activePlayMode.value)
                } else {
                    mappingEngine.onKeyUp(keyCode)
                }
                val dm = resources.displayMetrics
                appScope.launch {
                    commands.forEach { cmd ->
                        if (cmd is com.touchbridge.app.engine.TouchCommand.SwitchMode) {
                            setPlayMode(cmd.nextMode)
                        } else {
                            backendManager.dispatch(preferredBackend, cmd, dm.widthPixels, dm.heightPixels)
                        }
                    }
                }
            }
        }

        controllerEngine.onMotionEventCallback = { lx, ly, _, _ ->
            val profile = _activeProfile.value
            if (profile != null && !_isMappingPaused.value) {
                val commands = mappingEngine.onLeftStickMotion(lx, ly, profile)
                if (commands.isNotEmpty()) {
                    val dm = resources.displayMetrics
                    appScope.launch {
                        commands.forEach { cmd ->
                            backendManager.dispatch(preferredBackend, cmd, dm.widthPixels, dm.heightPixels)
                        }
                    }
                }
            }
        }
    }

    fun togglePlayMode() {
        val next = if (_activePlayMode.value == PlayMode.ATTACK) PlayMode.DEFENCE else PlayMode.ATTACK
        setPlayMode(next)
    }

    fun setPlayMode(mode: PlayMode) {
        _activePlayMode.value = mode
        appScope.launch { preferencesManager.setPlayMode(mode) }
    }

    fun toggleMappingPaused() {
        val next = !_isMappingPaused.value
        _isMappingPaused.value = next
        if (next) {
            val dm = resources.displayMetrics
            appScope.launch {
                mappingEngine.releaseAll()
                backendManager.releaseAll(dm.widthPixels, dm.heightPixels)
            }
        }
        appScope.launch { preferencesManager.setMappingPaused(next) }
    }

    override fun onTerminate() {
        super.onTerminate()
        controllerEngine.stop()
        backendManager.shutdown()
    }
}
