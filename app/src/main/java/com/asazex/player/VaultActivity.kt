package com.asazex.player

import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.text.method.DigitsKeyListener
import android.util.Patterns
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.PopupMenu
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.core.content.FileProvider
import com.asazex.player.data.AdminSyncManager
import com.asazex.player.data.TransferDestination
import com.asazex.player.data.TransferItem
import com.asazex.player.data.VaultMoveController
import com.asazex.player.data.VaultMover
import com.asazex.player.data.VaultAccountStore
import com.asazex.player.data.WatchedStore
import com.asazex.player.util.FormatUtils
import com.asazex.player.databinding.ActivityVaultBinding
import com.asazex.player.model.VaultEntry
import com.asazex.player.model.VaultFolderItem
import com.asazex.player.model.VaultItem
import com.asazex.player.ui.MiniAudioBar
import com.asazex.player.ui.TransferController
import com.asazex.player.ui.VaultAdapter
import com.asazex.player.util.FileTransferLogic
import com.asazex.player.util.MovePickerLogic
import com.asazex.player.util.PerfLog
import com.asazex.player.util.PinLogic
import com.asazex.player.util.VaultLogic
import java.io.File
import java.util.concurrent.Executors

/**
 * Privacy Vault: a local Gmail + password account (no server, no real Google
 * sign-in — see VaultAccountStore) guards photos/videos copied into the app's
 * private internal storage (filesDir/vault) and the originals are
 * deleted from MediaStore (v3.0 true move), so they disappear from
 * every gallery and player until restored. The vault auto-locks whenever this screen is left.
 */
class VaultActivity : AppCompatActivity() {

    private lateinit var binding: ActivityVaultBinding
    private lateinit var account: VaultAccountStore
    private val executor = Executors.newSingleThreadExecutor()
    private var unlocked = false
    private var items: List<VaultItem> = emptyList()

    // v3.2 PIN: true only after "Forgot PIN?" in this visit, so the
    // password screen shows instead of bouncing back to the PIN screen.
    // Reset on lock/unlock, so the next visit asks for the PIN first.
    private var passwordFallback = false

    // Settings "Private Folder PIN" row: open PIN management right after
    // the user unlocks (PIN or password), never before authentication.
    private var pendingPinManage = false

    // Guards the PIN watcher while a wrong PIN shakes and clears.
    private var pinVerifying = false

    // v2.3 vault folders: null = main vault root, otherwise the open folder.
    private var currentFolder: VaultFolderItem? = null

    // v3.6 home parity: section chips, search, sort, photo grid.
    private var section = VaultLogic.VaultSection.ALL
    private var sortMode = VaultLogic.VaultSort.DATE_NEW
    private var searchQuery = ""
    private var outsideItems: List<VaultItem> = emptyList()
    private val searchHandler =
        android.os.Handler(android.os.Looper.getMainLooper())
    private val searchRunnable = Runnable { if (unlocked) refresh() }
    private val currentDir: File get() = currentFolder?.dir ?: vaultDir

    // v3.8 Copy/Cut/Paste + multi-select inside Privacy.
    private lateinit var transferController: TransferController
    private var selectionMode: Boolean = false
    private var selectedKeys: Set<String> = emptySet()
    private lateinit var miniAudioBar: MiniAudioBar
    // v3.8 speed: outside-copy state cache (path -> checkedAt to
    // exists). Checking it queries MediaStore per file; doing that
    // on every refresh/search made Privacy very slow.
    private val outsideCache = mutableMapOf<String, Pair<Long, Boolean>>()

    private val adapter = VaultAdapter(
        onClick = { item -> openItem(item) },
        onMenu = { item, anchor -> showItemMenu(item, anchor) },
        onFolderClick = { folder -> openFolder(folder) },
        onFolderMenu = { folder, anchor -> showFolderMenu(folder, anchor) },
        onLongClick = { item -> enterSelection(item.file.absolutePath) },
        onToggleSelect = { item -> toggleSelection(item.file.absolutePath) }
    )

    private val pickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) importItems(uris)
        }

    private val vaultDeleteLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            pickerOpen = true
            vaultMover.onConsentResult(result.resultCode == RESULT_OK)
        }

    // v3.6: delete outside copies of copy-hidden files.
    private var cleanupPending: List<VaultItem> = emptyList()
    private val cleanupLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
            pickerOpen = true
            verifyCleanup()
        }

    private val vaultMover: VaultMoveController by lazy {
        VaultMoveController(
            activity = this,
            executor = executor,
            launchConsent = { sender ->
                pickerOpen = true
                binding.vaultProgress.visibility = View.GONE
                vaultDeleteLauncher.launch(
                    IntentSenderRequest.Builder(sender).build()
                )
            },
            onBusy = { busy ->
                binding.vaultProgress.visibility =
                    if (busy) View.VISIBLE else View.GONE
            },
            onDone = { refresh() }
        )
    }

    private val vaultDir: File get() = File(filesDir, "vault").apply { mkdirs() }

    private val transferDeleteLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            pickerOpen = true
            transferController.onDeleteConsentResult(
                result.resultCode == RESULT_OK
            )
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityVaultBinding.inflate(layoutInflater)
        setContentView(binding.root)
        account = VaultAccountStore(this)
        transferController = TransferController(
            activity = this,
            executor = executor,
            launchDeleteConsent = { sender ->
                pickerOpen = true
                transferDeleteLauncher.launch(
                    IntentSenderRequest.Builder(sender).build()
                )
            },
            currentDestination = {
                if (unlocked) {
                    TransferDestination.Vault(
                        currentDir,
                        currentFolder?.let { "Privacy/${it.name}" }
                            ?: "Privacy"
                    )
                } else {
                    null
                }
            },
            onChanged = {
                outsideCache.clear()
                refresh()
            },
            // Opening the Move/Copy screen must not auto-lock Privacy.
            onPickerLaunching = { pickerOpen = true }
        )
        transferController.attach(binding.root)
        transferController.hidePasteBar()
        // v3.9 mini audio bar (Privacy audio shows a generic title).
        miniAudioBar = MiniAudioBar(
            activity = this,
            bottomMarginDp = { if (transferController.selectionVisible) 72 else 0 },
            visibleGate = { unlocked }
        )
        miniAudioBar.attach(binding.root)

        binding.vaultRecycler.layoutManager = LinearLayoutManager(this)
        binding.vaultRecycler.adapter = adapter
        wireHomeParity()
        binding.vaultBack.setOnClickListener { goBack() }
        binding.lockButton.setOnClickListener { lock() }
        binding.newFolderButton.setOnClickListener { showCreateFolderDialog() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = goBack()
        })
        binding.addButton.setOnClickListener {
            pickerOpen = true
            pickerLauncher.launch(arrayOf("*/*"))
        }
        binding.authButton.setOnClickListener { submitAuth() }
        // v3.2 Private Folder PIN wiring.
        pendingPinManage = intent.getBooleanExtra(EXTRA_MANAGE_PIN, false)
        binding.pinBack.setOnClickListener { finish() }
        binding.pinInfoButton.setOnClickListener { showPinInfoDialog() }
        binding.authInfoButton.setOnClickListener { showPinInfoDialog() }
        binding.vaultInfoButton.setOnClickListener { showPinInfoDialog() }
        binding.forgotPinButton.setOnClickListener { showForgotPinDialog() }
        binding.pinButton.setOnClickListener { showPinManageDialog() }
        binding.pinOfferButton.setOnClickListener { offerSetPinFromAuth() }
        binding.pinInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val raw = s?.toString().orEmpty()
                val clean = PinLogic.sanitizeInput(raw)
                if (raw != clean) {
                    binding.pinInput.setText(clean)
                    binding.pinInput.setSelection(clean.length)
                    return
                }
                updatePinBoxes(clean.length)
                if (clean.length == PinLogic.PIN_LENGTH && !pinVerifying) {
                    verifyEnteredPin(clean)
                }
            }
        })
        showAuth()
    }

    override fun onStop() {
        super.onStop()
        // Auto-lock when leaving the vault (but not for the system picker /
        // trash confirmation, which keep this activity as the task root and
        // return here; those set isChangingConfigurations=false too, so we
        // only lock when the activity is actually finishing or backgrounded
        // via Home — simplest safe behaviour: lock unless a picker is open).
        if (!pickerOpen && unlocked) lock()
    }

    override fun onPause() {
        if (::miniAudioBar.isInitialized) miniAudioBar.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        executor.shutdown()
        super.onDestroy()
    }

    private var pickerOpen = false

    override fun onResume() {
        super.onResume()
        pickerOpen = false
        if (::miniAudioBar.isInitialized) miniAudioBar.onResume()
        // v3.6: NEW label / folder badge drop after watching in player.
        if (unlocked) refresh()
    }


    // ----- v3.6 home parity wiring -----

    private fun wireHomeParity() {
        val chips = listOf(
            binding.chipVaultAll to VaultLogic.VaultSection.ALL,
            binding.chipVaultVideos to VaultLogic.VaultSection.VIDEOS,
            binding.chipVaultPhotos to VaultLogic.VaultSection.PHOTOS,
            binding.chipVaultMusic to VaultLogic.VaultSection.MUSIC,
            binding.chipVaultFiles to VaultLogic.VaultSection.FILES
        )
        chips.forEach { (chip, sec) ->
            chip.setOnClickListener {
                section = sec
                updateChipSelection()
                refresh()
            }
        }
        updateChipSelection()
        binding.vaultSearchButton.setOnClickListener {
            binding.vaultSearchBar.visibility = View.VISIBLE
            binding.vaultSearchInput.requestFocus()
        }
        binding.vaultSearchClose.setOnClickListener {
            searchQuery = ""
            binding.vaultSearchInput.text?.clear()
            binding.vaultSearchBar.visibility = View.GONE
            refresh()
        }
        binding.vaultSearchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                searchQuery = s?.toString().orEmpty().trim()
                // v3.7: debounce — no full vault rescan per keystroke.
                searchHandler.removeCallbacks(searchRunnable)
                searchHandler.postDelayed(searchRunnable, 300)
            }
        })
        binding.vaultSortButton.setOnClickListener { showSortDialog() }
        binding.cleanupButton.setOnClickListener { startCleanup(outsideItems) }
        binding.playFab.setOnClickListener {
            val playable = items.filter { it.isVideo || it.isAudio }
            if (playable.isNotEmpty()) openItem(playable.first())
        }
    }

    private fun updateChipSelection() {
        val chips = listOf(
            binding.chipVaultAll to VaultLogic.VaultSection.ALL,
            binding.chipVaultVideos to VaultLogic.VaultSection.VIDEOS,
            binding.chipVaultPhotos to VaultLogic.VaultSection.PHOTOS,
            binding.chipVaultMusic to VaultLogic.VaultSection.MUSIC,
            binding.chipVaultFiles to VaultLogic.VaultSection.FILES
        )
        chips.forEach { (chip, sec) ->
            chip.setBackgroundResource(
                if (sec == section) R.drawable.bg_home_chip_selected
                else R.drawable.bg_home_chip
            )
        }
    }

    private fun showSortDialog() {
        val options = listOf(
            VaultLogic.VaultSort.NAME to R.string.vault_sort_name,
            VaultLogic.VaultSort.DATE_NEW to R.string.vault_sort_date_new,
            VaultLogic.VaultSort.DATE_OLD to R.string.vault_sort_date_old,
            VaultLogic.VaultSort.SIZE_BIG to R.string.vault_sort_size_big,
            VaultLogic.VaultSort.SIZE_SMALL to R.string.vault_sort_size_small
        )
        AlertDialog.Builder(this)
            .setTitle(R.string.vault_sort_title)
            .setSingleChoiceItems(
                options.map { getString(it.second) }.toTypedArray(),
                options.indexOfFirst { it.first == sortMode }
            ) { dialog, which ->
                sortMode = options[which].first
                dialog.dismiss()
                refresh()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ----- Auth -----

    /**
     * Entry dispatcher (v3.2): account + PIN set -> PIN screen first
     * (unless the user just tapped "Forgot PIN?"); otherwise the
     * existing Gmail/password screen, unchanged.
     */
    private fun showAuth() {
        if (!passwordFallback &&
            PinLogic.shouldShowPinFirst(account.hasAccount, account.hasPin)
        ) {
            showPin()
        } else {
            showPasswordAuth()
        }
    }

    private fun showPin() {
        unlocked = false
        currentFolder = null
        pinVerifying = false
        binding.pinContainer.visibility = View.VISIBLE
        binding.authContainer.visibility = View.GONE
        binding.authInfoButton.visibility = View.GONE
        binding.vaultContainer.visibility = View.GONE
        binding.addButton.visibility = View.GONE
        binding.playFab.visibility = View.GONE
        binding.pinError.visibility = View.GONE
        binding.pinInput.text?.clear()
        updatePinBoxes(0)
        binding.pinInput.requestFocus()
        binding.pinInput.post {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(binding.pinInput, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun updatePinBoxes(enteredLength: Int) {
        val boxes = listOf(
            binding.pinBox1, binding.pinBox2, binding.pinBox3, binding.pinBox4
        )
        PinLogic.boxStates(enteredLength).forEachIndexed { index, filled ->
            boxes[index].text = if (filled) "●" else ""
        }
    }

    private fun verifyEnteredPin(pin: String) {
        if (account.verifyPin(pin)) {
            binding.pinInput.text?.clear()
            hideKeyboard()
            unlock()
        } else {
            pinVerifying = true
            binding.pinError.visibility = View.VISIBLE
            android.animation.ObjectAnimator.ofFloat(
                binding.pinBoxes, "translationX",
                0f, -18f, 18f, -12f, 12f, -6f, 6f, 0f
            ).setDuration(350).start()
            binding.pinBoxes.postDelayed({
                pinVerifying = false
                if (!unlocked && !isFinishing && !isDestroyed) {
                    binding.pinInput.text?.clear()
                    updatePinBoxes(0)
                    binding.pinInput.requestFocus()
                }
            }, 400)
        }
    }

    private fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(binding.root.windowToken, 0)
    }

    private fun showForgotPinDialog() {
        AlertDialog.Builder(this)
            .setTitle(R.string.pin_forgot_title)
            .setMessage(R.string.pin_forgot_msg)
            .setPositiveButton(R.string.pin_use_password) { _, _ ->
                passwordFallback = true
                binding.pinInput.text?.clear()
                showAuth()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showPinInfoDialog() {
        AlertDialog.Builder(this)
            .setTitle(R.string.pin_info_title)
            .setMessage(R.string.pin_info_msg)
            .setPositiveButton(R.string.ok, null)
            .show()
    }

    private fun showPasswordAuth() {
        unlocked = false
        currentFolder = null
        binding.pinContainer.visibility = View.GONE
        binding.authContainer.visibility = View.VISIBLE
        binding.authInfoButton.visibility = View.VISIBLE
        binding.vaultContainer.visibility = View.GONE
        binding.addButton.visibility = View.GONE
        binding.playFab.visibility = View.GONE
        binding.authError.visibility = View.GONE
        binding.passwordInput.text?.clear()
        binding.confirmInput.text?.clear()
        // v2.3 entry flow: FIRST time = Gmail + password twice (confirm).
        // Every time after that = password only, no Gmail typing.
        when (VaultLogic.authMode(account.hasAccount)) {
            VaultLogic.AuthMode.LOGIN_PASSWORD_ONLY -> {
                binding.authTitle.setText(R.string.vault_unlock_title)
                binding.authButton.setText(R.string.vault_unlock)
                binding.emailInput.visibility = View.GONE
                binding.confirmInput.visibility = View.GONE
                binding.passwordInput.setHint(R.string.vault_password_only_hint)
                val masked = VaultLogic.maskedEmail(account.email)
                binding.authHint.visibility = View.VISIBLE
                binding.authHint.text =
                    getString(R.string.vault_account_hint, masked) +
                        "\n" + getString(R.string.vault_forgot)
                binding.authHint.setOnClickListener {
                    AlertDialog.Builder(this)
                        .setTitle(R.string.vault_forgot)
                        .setMessage(R.string.vault_forgot_msg)
                        .setPositiveButton(R.string.ok, null)
                        .show()
                }
            }
            VaultLogic.AuthMode.REGISTER -> {
                binding.authTitle.setText(R.string.vault_register_title)
                binding.authButton.setText(R.string.vault_create_account)
                binding.emailInput.visibility = View.VISIBLE
                binding.confirmInput.visibility = View.VISIBLE
                binding.passwordInput.setHint(R.string.vault_password_hint)
                binding.authHint.visibility = View.GONE
                binding.authHint.setOnClickListener(null)
            }
        }
        // v3.2: no PIN yet -> offer to set one. Tapping it still requires
        // the vault password first (see offerSetPinFromAuth), so nobody
        // else can put a PIN on this Privacy folder.
        binding.pinOfferButton.visibility =
            if (account.hasAccount && !account.hasPin) View.VISIBLE else View.GONE
    }

    private fun submitAuth() {
        val password = binding.passwordInput.text?.toString().orEmpty()
        when (VaultLogic.authMode(account.hasAccount)) {
            VaultLogic.AuthMode.LOGIN_PASSWORD_ONLY -> {
                if (account.verifyPassword(password)) {
                    unlock()
                } else {
                    binding.passwordInput.text?.clear()
                    android.animation.ObjectAnimator.ofFloat(
                        binding.passwordInput, "translationX",
                        0f, -18f, 18f, -12f, 12f, -6f, 6f, 0f
                    ).setDuration(350).start()
                    showError(getString(R.string.vault_wrong_password))
                }
            }
            VaultLogic.AuthMode.REGISTER -> {
                val email = binding.emailInput.text?.toString()?.trim().orEmpty()
                val confirm = binding.confirmInput.text?.toString().orEmpty()
                val error = when {
                    !Patterns.EMAIL_ADDRESS.matcher(email).matches() ->
                        VaultLogic.RegisterError.INVALID_EMAIL
                    else -> VaultLogic.validateRegister(email, password, confirm)
                }
                when (error) {
                    VaultLogic.RegisterError.NONE -> {
                        account.register(email, password)
                        unlock()
                        // Just authenticated by creating the account: offer
                        // the optional PIN right away (skippable).
                        if (!pendingPinManage) {
                            AlertDialog.Builder(this)
                                .setTitle(R.string.pin_set_title)
                                .setMessage(R.string.pin_offer_after_register)
                                .setPositiveButton(R.string.pin_set_offer) { _, _ ->
                                    showSetPinDialog()
                                }
                                .setNegativeButton(R.string.pin_later, null)
                                .show()
                        }
                    }
                    VaultLogic.RegisterError.INVALID_EMAIL ->
                        showError(getString(R.string.vault_invalid_email))
                    VaultLogic.RegisterError.SHORT_PASSWORD ->
                        showError(getString(R.string.vault_short_password))
                    VaultLogic.RegisterError.MISMATCH ->
                        showError(getString(R.string.vault_password_mismatch))
                }
            }
        }
    }

    private fun showError(message: String) {
        binding.authError.text = message
        binding.authError.visibility = View.VISIBLE
    }

    private fun unlock() {
        unlocked = true
        // Admin sync (metadata only, opt-in, throttled): on unlock,
        // not on every refresh/keystroke (v3.7 speed).
        AdminSyncManager.syncAsync(this)
        passwordFallback = false
        binding.pinContainer.visibility = View.GONE
        binding.authContainer.visibility = View.GONE
        binding.authInfoButton.visibility = View.GONE
        binding.vaultContainer.visibility = View.VISIBLE
        binding.addButton.visibility = View.VISIBLE
        refresh()
        if (pendingPinManage) {
            pendingPinManage = false
            binding.vaultContainer.post { showPinManageDialog() }
        }
    }

    private fun lock() {
        selectionMode = false
        selectedKeys = emptySet()
        if (::transferController.isInitialized) {
            transferController.hideSelection()
            transferController.hidePasteBar()
        }
        items = emptyList()
        adapter.submitEntries(emptyList())
        passwordFallback = false
        binding.pinInput.text?.clear()
        showAuth()
    }

    // ----- PIN set / change / remove (v3.2) -----

    /** PIN offer on the password screen: password confirmation first. */
    private fun offerSetPinFromAuth() {
        confirmIdentity(
            messageRes = R.string.pin_need_password_first,
            passwordOnly = true
        ) { showSetPinDialog() }
    }

    /** Inside the unlocked vault (PIN chip / Settings row after unlock). */
    private fun showPinManageDialog() {
        if (!account.hasPin) {
            showSetPinDialog()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.pin_manage_title)
            .setItems(
                arrayOf(
                    getString(R.string.pin_change),
                    getString(R.string.pin_remove)
                )
            ) { _, which ->
                // Changing/removing always re-confirms PIN or password,
                // even inside the unlocked vault.
                confirmIdentity {
                    if (which == 0) {
                        showSetPinDialog(changing = true)
                    } else {
                        account.clearPin()
                        Toast.makeText(
                            this, R.string.pin_removed, Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /**
     * Ask for the current PIN or the vault password before a PIN change.
     * With [passwordOnly] (setting a first PIN from the lock screen) only
     * the password counts. Wrong entry keeps the dialog open.
     */
    private fun confirmIdentity(
        messageRes: Int = R.string.pin_confirm_msg,
        passwordOnly: Boolean = false,
        onConfirmed: () -> Unit
    ) {
        val input = EditText(this).apply {
            hint = getString(
                if (passwordOnly) R.string.vault_password_only_hint
                else R.string.pin_identity_hint
            )
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine()
        }
        val error = TextView(this).apply {
            setText(R.string.pin_confirm_wrong)
            setTextColor(getColor(R.color.badge_red))
            visibility = View.GONE
        }
        val container = dialogContainer(input, error)
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.pin_confirm_title)
            .setMessage(messageRes)
            .setView(container)
            .setPositiveButton(R.string.ok, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val entered = input.text?.toString().orEmpty()
                val ok = account.verifyPassword(entered) ||
                    (!passwordOnly && account.verifyPin(entered))
                if (ok) {
                    dialog.dismiss()
                    onConfirmed()
                } else {
                    error.visibility = View.VISIBLE
                    input.text?.clear()
                }
            }
        }
        dialog.show()
    }

    /** Enter a new 4-digit PIN twice; errors stay in the dialog. */
    private fun showSetPinDialog(changing: Boolean = false) {
        fun pinField(hintRes: Int) = EditText(this).apply {
            hint = getString(hintRes)
            inputType = InputType.TYPE_CLASS_NUMBER or
                InputType.TYPE_NUMBER_VARIATION_PASSWORD
            keyListener = DigitsKeyListener.getInstance("0123456789")
            filters = arrayOf(InputFilter.LengthFilter(PinLogic.PIN_LENGTH))
            setSingleLine()
        }
        val newPin = pinField(R.string.pin_new_hint)
        val confirmPin = pinField(R.string.pin_confirm_hint)
        val error = TextView(this).apply {
            setTextColor(getColor(R.color.badge_red))
            visibility = View.GONE
        }
        val container = dialogContainer(newPin, confirmPin, error)
        val dialog = AlertDialog.Builder(this)
            .setTitle(
                if (changing) R.string.pin_change_title
                else R.string.pin_set_title
            )
            .setMessage(R.string.pin_set_msg)
            .setView(container)
            .setPositiveButton(R.string.pin_set_button, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val pin = newPin.text?.toString().orEmpty()
                val confirm = confirmPin.text?.toString().orEmpty()
                when (PinLogic.validateNewPin(pin, confirm)) {
                    PinLogic.PinError.NONE -> {
                        if (account.setPin(pin)) {
                            dialog.dismiss()
                            Toast.makeText(
                                this, R.string.pin_saved, Toast.LENGTH_LONG
                            ).show()
                        } else {
                            error.setText(R.string.vault_failed)
                            error.visibility = View.VISIBLE
                        }
                    }
                    PinLogic.PinError.WRONG_LENGTH -> {
                        error.setText(R.string.pin_error_length)
                        error.visibility = View.VISIBLE
                    }
                    PinLogic.PinError.NON_DIGIT -> {
                        error.setText(R.string.pin_error_digits)
                        error.visibility = View.VISIBLE
                    }
                    PinLogic.PinError.MISMATCH -> {
                        error.setText(R.string.pin_error_mismatch)
                        error.visibility = View.VISIBLE
                        confirmPin.text?.clear()
                    }
                }
            }
        }
        dialog.show()
    }

    private fun dialogContainer(vararg views: View): LinearLayout {
        val pad = (20 * resources.displayMetrics.density).toInt()
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            views.forEach { addView(it) }
        }
    }

    /** Back: folder -> main vault -> leave. Never traps the user. */
    private fun goBack() {
        if (selectionMode) {
            exitSelection()
        } else if (unlocked && currentFolder != null) {
            currentFolder = null
            refresh()
        } else {
            finish()
        }
    }

    private fun openFolder(folder: VaultFolderItem) {
        currentFolder = folder
        section = VaultLogic.VaultSection.ALL
        updateChipSelection()
        refresh()
    }

    // ----- v3.8 multi-select + Copy/Cut/Paste -----

    private fun vaultTransferItem(item: VaultItem) = TransferItem(
        key = item.file.absolutePath,
        displayName = item.displayName,
        mimeType = item.mimeType.ifBlank {
            VaultMover.mimeForName(item.displayName)
        },
        sizeBytes = item.sizeBytes,
        vaultFile = item.file
    )

    private fun enterSelection(key: String) {
        selectionMode = true
        selectedKeys = setOf(key)
        syncSelectionUi()
    }

    private fun toggleSelection(key: String) {
        selectedKeys = FileTransferLogic.toggleSelection(selectedKeys, key)
        if (selectedKeys.isEmpty()) exitSelection() else syncSelectionUi()
    }

    private fun exitSelection() {
        selectionMode = false
        selectedKeys = emptySet()
        adapter.selectionMode = false
        adapter.selectedKeys = emptySet()
        if (::transferController.isInitialized) {
            transferController.hideSelection()
        }
        adapter.notifyDataSetChanged()
    }

    private fun syncSelectionUi() {
        adapter.selectionMode = selectionMode
        adapter.selectedKeys = selectedKeys
        adapter.notifyDataSetChanged()
        if (selectionMode) {
            transferController.showSelection(
                count = selectedKeys.size,
                total = items.size,
                actions = TransferController.SelectionActions(
                    onPlay = {
                        val first = selectedVaultItems().firstOrNull()
                        exitSelection()
                        if (first != null) openItem(first)
                    },
                    onInfo = { infoSelected() },
                    onOverflow = { anchor -> selectionOverflow(anchor) },
                    onSelectAll = {
                        selectedKeys = FileTransferLogic.selectAllKeys(
                            items.map { it.file.absolutePath }
                        )
                        syncSelectionUi()
                    },
                    onMove = { copyCutSelected(FileTransferLogic.Mode.CUT) },
                    onCopy = { copyCutSelected(FileTransferLogic.Mode.COPY) },
                    onPlaylist = {
                        Toast.makeText(
                            this,
                            "Privacy-র ফাইল প্লেলিস্টে যোগ করা যায় না",
                            Toast.LENGTH_LONG
                        ).show()
                    },
                    onLockPrivate = { restoreSelected() },
                    onRename = {
                        val first = selectedVaultItems().firstOrNull()
                        if (first != null &&
                            MovePickerLogic.renameEnabled(selectedKeys.size)
                        ) {
                            exitSelection()
                            showRenameDialog(first)
                        }
                    },
                    onDelete = { deleteSelected() },
                    onClose = { exitSelection() },
                    renameEnabled = MovePickerLogic.renameEnabled(selectedKeys.size),
                    lockPrivateLabel = "Restore"
                )
            )
        }
        if (::miniAudioBar.isInitialized) miniAudioBar.refresh()
    }

    private fun copyCutSelected(mode: FileTransferLogic.Mode) {
        val chosen = selectedVaultItems().map { vaultTransferItem(it) }
        selectionMode = false
        selectedKeys = emptySet()
        adapter.selectionMode = false
        adapter.selectedKeys = emptySet()
        adapter.notifyDataSetChanged()
        transferController.startCopyCut(mode, chosen)
    }

    // ----- v3.9 selection toolbar actions (Privacy) -----

    private fun selectedVaultItems(): List<VaultItem> =
        items.filter { it.file.absolutePath in selectedKeys }

    private fun infoSelected() {
        val chosen = selectedVaultItems()
        if (chosen.size == 1) {
            showProperties(chosen.first())
            return
        }
        val totalSize = chosen.sumOf { it.sizeBytes.coerceAtLeast(0) }
        AlertDialog.Builder(this)
            .setTitle(R.string.vault_properties_title)
            .setMessage(
                "${chosen.size}টি ফাইল সিলেক্ট হয়েছে\n" +
                    "মোট সাইজ: ${FormatUtils.fileSize(totalSize)}"
            )
            .setPositiveButton(R.string.ok, null)
            .show()
    }

    private fun selectionOverflow(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, "Select all")
        popup.menu.add(0, 2, 1, "Invert selection")
        popup.menu.add(0, 3, 2, getString(R.string.vault_menu_share))
        popup.menu.add(0, 4, 3, getString(R.string.vault_properties_title))
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> {
                    selectedKeys = FileTransferLogic.selectAllKeys(
                        items.map { it.file.absolutePath }
                    )
                    syncSelectionUi()
                    true
                }
                2 -> {
                    selectedKeys = MovePickerLogic.invertSelection(
                        selectedKeys, items.map { it.file.absolutePath }
                    )
                    if (selectedKeys.isEmpty()) exitSelection()
                    else syncSelectionUi()
                    true
                }
                3 -> {
                    val first = selectedVaultItems().firstOrNull()
                    exitSelection()
                    if (first != null) shareItem(first)
                    true
                }
                4 -> { infoSelected(); true }
                else -> false
            }
        }
        popup.show()
    }

    /** Tag/Private toolbar slot inside Privacy = restore to gallery. */
    private fun restoreSelected() {
        val chosen = selectedVaultItems()
        if (chosen.isEmpty()) return
        exitSelection()
        binding.vaultProgress.visibility = View.VISIBLE
        executor.execute {
            var restored = 0
            var failed = 0
            chosen.forEach { item ->
                val outcome = VaultMover.restoreDetailed(this, item.file)
                if (outcome.success) {
                    VaultLogic.deleteVaultFile(item.file)
                    restored++
                } else {
                    failed++
                }
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                binding.vaultProgress.visibility = View.GONE
                refresh()
                Toast.makeText(
                    this,
                    if (failed == 0) {
                        "${restored}টি ফাইল গ্যালারিতে ফিরে গেছে"
                    } else {
                        "${restored}টি ফিরেছে, ${failed}টি ফেরানো যায়নি — " +
                            "সেগুলো Privacy-তেই আছে"
                    },
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun deleteSelected() {
        val chosen = selectedVaultItems()
        if (chosen.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle(R.string.vault_delete_title)
            .setMessage("${chosen.size}টি ফাইল Privacy থেকে মুছে ফেলবেন?")
            .setPositiveButton(R.string.vault_delete) { _, _ ->
                exitSelection()
                chosen.forEach { VaultLogic.deleteVaultFile(it.file) }
                refresh()
                Toast.makeText(this, R.string.vault_deleted, Toast.LENGTH_SHORT)
                    .show()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ----- Vault contents -----

    private fun refresh() {
        if (!unlocked) return
        binding.vaultProgress.visibility = View.VISIBLE
        val folderSnapshot = currentFolder
        val sectionSnapshot = section
        val querySnapshot = searchQuery.lowercase()
        val sortSnapshot = sortMode
        executor.execute {
            // v3.7 speed: ONE scan of the vault. Previously every
            // refresh (and every search keystroke) re-listed folders,
            // re-read every sidecar and re-queried MediaStore several
            // times per file, which made Privacy feel very slow.
            val watched = WatchedStore(this).watchedKeys()
            // v3.8 speed: list each folder's files ONCE and count
            // from that scan (listFolders used to list them again).
            val folderDirs = VaultLogic.listFolderDirs(vaultDir)
            val rootFiles = VaultLogic.vaultFiles(vaultDir)
            val folderFiles = folderDirs.associate { (_, dir) ->
                dir.absolutePath to VaultLogic.vaultFiles(dir)
            }
            val folders = folderDirs.map { (name, dir) ->
                VaultLogic.VaultFolder(
                    name, dir, folderFiles[dir.absolutePath]?.size ?: 0
                )
            }
            val itemCache = HashMap<String, VaultItem>()
            fun toItem(file: File): VaultItem =
                itemCache.getOrPut(file.absolutePath) {
                    val meta = VaultLogic.readMeta(file)
                    val name = meta?.displayName?.takeIf { it.isNotBlank() }
                        ?: displayName(file)
                    val kind = VaultLogic.restoreKind(meta?.mimeType, name)
                    // Cheap check first: known original path on disk.
                    // MediaStore state is cached for a minute (v3.8):
                    // querying it per file on every refresh/search
                    // was a main Privacy slowness.
                    val outside = meta != null && when {
                        meta.originalPath.isNotBlank() &&
                            File(meta.originalPath).exists() -> true
                        else -> {
                            val cacheKey = file.absolutePath
                            val cached = outsideCache[cacheKey]
                            val now = System.currentTimeMillis()
                            if (cached != null && now - cached.first < 60_000L) {
                                cached.second
                            } else {
                                val value = VaultLogic.needsOutsideCleanup(
                                    meta,
                                    VaultMover.originalStateForMeta(this, meta)
                                )
                                outsideCache[cacheKey] = now to value
                                value
                            }
                        }
                    }
                    VaultItem(
                        file = file,
                        displayName = name,
                        isVideo = kind == VaultLogic.RestoreKind.VIDEO,
                        isImage = kind == VaultLogic.RestoreKind.IMAGE,
                        isAudio = kind == VaultLogic.RestoreKind.AUDIO,
                        mimeType = meta?.mimeType.orEmpty(),
                        unseen = kind == VaultLogic.RestoreKind.VIDEO &&
                            VaultLogic.vaultWatchedKey(file.absolutePath) !in watched,
                        outsideExists = outside,
                        sizeBytes = file.length(),
                        modifiedMs = file.lastModified()
                    )
                }
            val everyFile = rootFiles + folderFiles.values.flatten()
            val outsideAll = everyFile.map { toItem(it) }
                .filter { it.outsideExists }
            val sourceFiles: List<File> = when {
                folderSnapshot != null ->
                    folderFiles[folderSnapshot.dir.absolutePath]
                        ?: VaultLogic.vaultFiles(folderSnapshot.dir)
                sectionSnapshot == VaultLogic.VaultSection.ALL -> rootFiles
                else -> everyFile
            }
            val comparator = VaultLogic.sortComparator(sortSnapshot)
            val loaded = sourceFiles.map { toItem(it) }
                .filter { item ->
                    VaultLogic.inSection(
                        sectionSnapshot,
                        VaultLogic.restoreKind(item.mimeType, item.displayName)
                    )
                }
                .filter {
                    querySnapshot.isEmpty() ||
                        it.displayName.lowercase().contains(querySnapshot)
                }
                .sortedWith { a, b ->
                    comparator.compare(
                        VaultLogic.SortKey(
                            a.displayName, a.modifiedMs, a.sizeBytes
                        ),
                        VaultLogic.SortKey(
                            b.displayName, b.modifiedMs, b.sizeBytes
                        )
                    )
                }
            val folderEntries = mutableListOf<VaultEntry>()
            if (folderSnapshot == null &&
                sectionSnapshot == VaultLogic.VaultSection.ALL &&
                querySnapshot.isEmpty()
            ) {
                folders.forEach { folder ->
                    val videos = folderFiles[folder.dir.absolutePath]
                        .orEmpty()
                        .map { toItem(it) }
                        .filter { it.isVideo }
                    folderEntries.add(
                        VaultEntry.Folder(
                            VaultFolderItem(
                                folder.name, folder.dir, folder.fileCount,
                                unseenCount = videos.count { it.unseen }
                            )
                        )
                    )
                }
            }
            runOnUiThread {
                if (isDestroyed || !unlocked) return@runOnUiThread
                binding.vaultProgress.visibility = View.GONE
                items = loaded
                outsideItems = outsideAll
                val grid = sectionSnapshot == VaultLogic.VaultSection.PHOTOS
                adapter.gridMode = grid
                binding.vaultRecycler.layoutManager =
                    if (grid) GridLayoutManager(this, 3)
                    else LinearLayoutManager(this)
                val entries = folderEntries +
                    loaded.map { VaultEntry.FileEntry(it) }
                adapter.submitEntries(entries)
                binding.vaultTitle.text = folderSnapshot?.name
                    ?: getString(R.string.vault_title)
                binding.newFolderButton.visibility =
                    if (folderSnapshot == null) View.VISIBLE else View.GONE
                binding.cleanupButton.visibility =
                    if (outsideAll.isNotEmpty()) View.VISIBLE else View.GONE
                if (outsideAll.isNotEmpty()) {
                    binding.cleanupButton.text = getString(
                        R.string.vault_cleanup_outside_count, outsideAll.size
                    )
                }
                binding.playFab.visibility =
                    if (loaded.any { it.isVideo || it.isAudio }) {
                        View.VISIBLE
                    } else {
                        View.GONE
                    }
                binding.vaultEmpty.setText(
                    if (folderSnapshot == null) R.string.vault_empty
                    else R.string.vault_empty_folder
                )
                binding.vaultEmpty.visibility =
                    if (entries.isEmpty()) View.VISIBLE else View.GONE
                if (!selectionMode) transferController.refreshPasteBar()
            }
        }
    }

    // ----- Folders (v2.3) -----

    private fun showCreateFolderDialog() {
        showFolderNameDialog(R.string.vault_create_folder_title, "") { name ->
            when (VaultLogic.createFolder(vaultDir, name)) {
                is VaultLogic.FolderResult.Ok -> {
                    refresh()
                    Toast.makeText(this, R.string.vault_folder_created, Toast.LENGTH_SHORT)
                        .show()
                }
                VaultLogic.FolderResult.Duplicate ->
                    Toast.makeText(this, R.string.vault_folder_duplicate, Toast.LENGTH_LONG)
                        .show()
                else ->
                    Toast.makeText(this, R.string.vault_folder_invalid, Toast.LENGTH_LONG)
                        .show()
            }
        }
    }

    private fun showFolderNameDialog(titleRes: Int, initial: String, onOk: (String) -> Unit) {
        val input = EditText(this).apply {
            hint = getString(R.string.vault_folder_name_hint)
            setText(initial)
            setSelection(text.length)
            setSingleLine()
        }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val container = android.widget.FrameLayout(this).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle(titleRes)
            .setView(container)
            .setPositiveButton(R.string.vault_create) { _, _ ->
                onOk(input.text?.toString().orEmpty())
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showFolderMenu(folder: VaultFolderItem, anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, R.string.vault_rename_folder)
        popup.menu.add(0, 2, 1, R.string.vault_delete_folder)
        popup.setOnMenuItemClickListener { menuItem ->
            when (menuItem.itemId) {
                1 -> {
                    showFolderNameDialog(R.string.vault_rename_folder, folder.name) { name ->
                        val result = VaultLogic.renameFolder(
                            vaultDir,
                            VaultLogic.VaultFolder(folder.name, folder.dir, folder.fileCount),
                            name
                        )
                        when (result) {
                            is VaultLogic.FolderResult.Ok -> refresh()
                            VaultLogic.FolderResult.Duplicate -> Toast.makeText(
                                this, R.string.vault_folder_duplicate, Toast.LENGTH_LONG
                            ).show()
                            else -> Toast.makeText(
                                this, R.string.vault_folder_invalid, Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                    true
                }
                2 -> { confirmDeleteFolder(folder); true }
                else -> false
            }
        }
        popup.show()
    }

    private fun confirmDeleteFolder(folder: VaultFolderItem) {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.vault_delete_folder_title, folder.name))
            .setMessage(getString(R.string.vault_delete_folder_msg, folder.fileCount))
            .setPositiveButton(R.string.vault_keep_files) { _, _ ->
                deleteFolder(folder, deleteFiles = false)
            }
            .setNegativeButton(R.string.vault_delete_files_too) { _, _ ->
                deleteFolder(folder, deleteFiles = true)
            }
            .setNeutralButton(R.string.cancel, null)
            .show()
    }

    private fun deleteFolder(folder: VaultFolderItem, deleteFiles: Boolean) {
        val ok = VaultLogic.deleteFolder(
            vaultDir,
            VaultLogic.VaultFolder(folder.name, folder.dir, folder.fileCount),
            deleteFiles
        )
        if (currentFolder?.dir == folder.dir) currentFolder = null
        refresh()
        Toast.makeText(
            this,
            if (ok) R.string.vault_folder_deleted else R.string.vault_failed,
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun showMoveDialog(item: VaultItem) {
        val folders = VaultLogic.listFolders(vaultDir)
        val targets = mutableListOf<Pair<String, File>>()
        if (currentFolder != null) {
            targets.add(getString(R.string.vault_main_vault) to vaultDir)
        }
        folders.filter { it.dir != currentDir }
            .forEach { targets.add(it.name to it.dir) }
        if (targets.isEmpty()) {
            Toast.makeText(this, R.string.vault_create_folder_title, Toast.LENGTH_LONG).show()
            if (currentFolder == null) showCreateFolderDialog()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.vault_move_to_folder)
            .setItems(targets.map { it.first }.toTypedArray()) { _, which ->
                val moved = VaultLogic.moveFile(item.file, targets[which].second)
                refresh()
                Toast.makeText(
                    this,
                    if (moved != null) R.string.vault_moved else R.string.vault_failed,
                    Toast.LENGTH_SHORT
                ).show()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun displayName(file: File): String =
        file.name.substringAfter('_', file.name)

    private fun isVideoFile(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in VIDEO_EXTENSIONS
    }

    private fun openItem(item: VaultItem) {
        pickerOpen = true // returning should not re-lock mid-flow
        when {
            item.isAudio -> {
                // v3.8: Privacy audio opens the music screen too.
                val playable = items.filter { it.isAudio }
                val index = playable.indexOf(item).coerceAtLeast(0)
                startActivity(
                    Intent(this, AudioPlayerActivity::class.java).apply {
                        putExtra(
                            AudioPlayerActivity.EXTRA_URIS,
                            playable.map {
                                Uri.fromFile(it.file).toString()
                            }.toTypedArray()
                        )
                        putExtra(
                            AudioPlayerActivity.EXTRA_TITLES,
                            playable.map { it.displayName }.toTypedArray()
                        )
                        putExtra(AudioPlayerActivity.EXTRA_INDEX, index)
                        putExtra(AudioPlayerActivity.EXTRA_IS_VAULT, true)
                    }
                )
            }
            item.isVideo -> {
                val playable = items.filter { it.isVideo }
                val index = playable.indexOf(item).coerceAtLeast(0)
                startActivity(
                    Intent(this, PlayerActivity::class.java).apply {
                        putExtra(
                            PlayerActivity.EXTRA_URIS,
                            playable.map { Uri.fromFile(it.file).toString() }.toTypedArray()
                        )
                        putExtra(
                            PlayerActivity.EXTRA_TITLES,
                            playable.map { it.displayName }.toTypedArray()
                        )
                        putExtra(PlayerActivity.EXTRA_INDEX, index)
                        putExtra(
                            PlayerActivity.EXTRA_MEDIA_TYPE,
                            PlayerActivity.MEDIA_VIDEO
                        )
                    }
                )
            }
            item.isImage -> startActivity(
                Intent(this, PhotoViewActivity::class.java)
                    .putExtra(PhotoViewActivity.EXTRA_PATH, item.file.absolutePath)
            )
            else -> {
                // Generic file: hand it to another app only on this tap,
                // through a temporary read grant.
                try {
                    val uri = FileProvider.getUriForFile(
                        this, packageName + ".fileprovider", item.file
                    )
                    val mime = item.mimeType.ifBlank {
                        VaultMover.mimeForName(item.displayName)
                    }
                    startActivity(
                        Intent.createChooser(
                            Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(uri, mime)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            },
                            item.displayName
                        )
                    )
                } catch (e: Exception) {
                    Toast.makeText(this, R.string.vault_open_failed, Toast.LENGTH_LONG)
                        .show()
                }
            }
        }
    }

    private fun showItemMenu(item: VaultItem, anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(
            0, 1, 0,
            if (item.isVideo || item.isAudio) R.string.vault_menu_play
            else R.string.vault_menu_open
        )
        popup.menu.add(0, 2, 1, R.string.vault_menu_share)
        popup.menu.add(0, 3, 2, R.string.vault_menu_rename)
        popup.menu.add(0, 4, 3, R.string.vault_menu_properties)
        popup.menu.add(0, 5, 4, R.string.vault_move_to_folder)
        popup.menu.add(0, 9, 5, R.string.menu_copy)
        popup.menu.add(0, 10, 6, R.string.menu_cut_file)
        if (item.isVideo) {
            // v4.2 ক্লিপ কাটো; clip screen warns it saves outside Privacy.
            popup.menu.add(0, 11, 7, R.string.menu_clip_cut)
            // v4.5 GIF বানাও; GIF screen warns it saves outside Privacy.
            popup.menu.add(0, 12, 7, R.string.menu_gif)
        }
        popup.menu.add(0, 6, 7, R.string.vault_menu_restore_out)
        if (item.outsideExists) {
            popup.menu.add(0, 7, 6, R.string.vault_cleanup_outside)
        }
        popup.menu.add(0, 8, 7, R.string.vault_delete)
        popup.setOnMenuItemClickListener { menuItem ->
            when (menuItem.itemId) {
                1 -> { openItem(item); true }
                2 -> { shareItem(item); true }
                3 -> { showRenameDialog(item); true }
                4 -> { showProperties(item); true }
                5 -> { showMoveDialog(item); true }
                9 -> {
                    transferController.startCopyCut(
                        FileTransferLogic.Mode.COPY,
                        listOf(vaultTransferItem(item))
                    ); true
                }
                10 -> {
                    transferController.startCopyCut(
                        FileTransferLogic.Mode.CUT,
                        listOf(vaultTransferItem(item))
                    ); true
                }
                11 -> {
                    startActivity(
                        ClipActivity.intent(
                            this,
                            Uri.fromFile(item.file),
                            item.displayName,
                            0L,
                            fromVault = true
                        )
                    ); true
                }
                12 -> {
                    startActivity(
                        GifActivity.intent(
                            this,
                            Uri.fromFile(item.file),
                            item.displayName,
                            0L,
                            fromVault = true
                        )
                    ); true
                }
                6 -> { restore(item); true }
                7 -> { startCleanup(listOf(item)); true }
                8 -> { confirmDelete(item); true }
                else -> false
            }
        }
        popup.show()
    }

    private fun shareItem(item: VaultItem) {
        try {
            val uri = FileProvider.getUriForFile(
                this, packageName + ".fileprovider", item.file
            )
            val mime = item.mimeType.ifBlank {
                VaultMover.mimeForName(item.displayName)
            }
            pickerOpen = true
            startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND).apply {
                        type = mime
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    },
                    getString(R.string.vault_share_warn)
                )
            )
        } catch (e: Exception) {
            Toast.makeText(this, R.string.vault_open_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun showRenameDialog(item: VaultItem) {
        val input = EditText(this).apply {
            setText(item.displayName)
            setSelection(text.length)
            setSingleLine()
        }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val container = android.widget.FrameLayout(this).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.vault_rename_title)
            .setView(container)
            .setPositiveButton(R.string.ok) { _, _ ->
                // v4.7: same validation as gallery rename; the
                // extension is kept so Restore still knows the type.
                val plan = com.asazex.player.util.PersonalizeLogic
                    .planRename(item.displayName, input.text?.toString())
                if (!plan.ok) {
                    Toast.makeText(
                        this, plan.errorBengali, Toast.LENGTH_LONG
                    ).show()
                } else if (!plan.unchanged) {
                    val newName = plan.displayName
                    val meta = VaultLogic.readMeta(item.file)
                    val updated = (meta ?: VaultLogic.VaultMeta(
                        displayName = item.displayName,
                        mimeType = item.mimeType,
                        relativePath = "",
                        sizeBytes = item.file.length(),
                        sha256 = ""
                    )).copy(displayName = newName)
                    VaultLogic.writeMeta(item.file, updated)
                    Toast.makeText(this, R.string.vault_renamed, Toast.LENGTH_SHORT)
                        .show()
                    refresh()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showProperties(item: VaultItem) {
        val meta = VaultLogic.readMeta(item.file)
        val date = FormatUtils.date(item.file.lastModified() / 1000)
        val message = buildString {
            append(item.displayName).append("\n\n")
            append("Size: ").append(FormatUtils.fileSize(item.file.length()))
            append("\nType: ").append(
                item.mimeType.ifBlank { VaultMover.mimeForName(item.displayName) }
            )
            if (date.isNotBlank()) append("\nDate: ").append(date)
            append("\nPrivacy folder: ").append(
                currentFolder?.name ?: getString(R.string.vault_main_vault)
            )
            if (item.outsideExists) {
                append("\n\n").append(getString(R.string.vault_outside_exists_warn))
            }
            val original = meta?.originalPath.orEmpty()
            if (original.isNotBlank()) append("\nOriginal: ").append(original)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.vault_properties_title)
            .setMessage(message)
            .setPositiveButton(R.string.ok, null)
            .show()
    }

    // ----- v3.6 outside-copy cleanup -----

    private fun startCleanup(targets: List<VaultItem>) {
        if (targets.isEmpty()) return
        cleanupPending = targets
        pickerOpen = true
        binding.vaultProgress.visibility = View.VISIBLE
        executor.execute {
            // v3.7: broken leftover rows (file gone, entry remains)
            // are removed directly; only real files need consent.
            val remaining = targets.filter { item ->
                val meta = VaultLogic.readMeta(item.file)
                val uri = meta?.let { VaultMover.findOriginalUri(this, it) }
                !(uri != null && VaultMover.isOrphanOutside(this, uri) &&
                    VaultMover.cleanupOrphanRow(this, uri))
            }
            val uris = remaining.mapNotNull { item ->
                VaultLogic.readMeta(item.file)?.let { meta ->
                    VaultMover.findOriginalUri(this, meta)
                }
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (uris.isEmpty()) {
                    verifyCleanup()
                    return@runOnUiThread
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    try {
                        val request = MediaStore.createDeleteRequest(
                            contentResolver, uris
                        )
                        cleanupLauncher.launch(
                            IntentSenderRequest.Builder(request.intentSender).build()
                        )
                    } catch (e: Exception) {
                        binding.vaultProgress.visibility = View.GONE
                        Toast.makeText(
                            this, R.string.vault_cleanup_failed, Toast.LENGTH_LONG
                        ).show()
                    }
                } else {
                    executor.execute {
                        uris.forEach { uri ->
                            try {
                                contentResolver.delete(uri, null, null)
                            } catch (e: Exception) { }
                        }
                        runOnUiThread { verifyCleanup() }
                    }
                }
            }
        }
    }

    private fun verifyCleanup() {
        val targets = cleanupPending
        cleanupPending = emptyList()
        executor.execute {
            val stillThere = targets.count { item ->
                val meta = VaultLogic.readMeta(item.file)
                meta != null && VaultMover.originalStateForMeta(this, meta) ==
                    VaultLogic.OriginalState.STILL_EXISTS
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                binding.vaultProgress.visibility = View.GONE
                Toast.makeText(
                    this,
                    if (stillThere == 0) R.string.vault_cleanup_done
                    else R.string.vault_cleanup_failed,
                    Toast.LENGTH_LONG
                ).show()
                refresh()
            }
        }
    }

    // ----- Import (v3.0 true move) -----

    private fun importItems(uris: List<Uri>) {
        // Move (default) into the folder that is open right now: verified
        // copy, then the original is deleted so no other gallery/player
        // can see it. Declining the system delete dialog rolls the copy
        // back and the file stays visible — never half-hidden.
        pickerOpen = true
        vaultMover.start(uris, currentDir)
    }

    // ----- Restore / delete -----

    private fun restore(item: VaultItem) {
        binding.vaultProgress.visibility = View.VISIBLE
        executor.execute {
            // v3.7: vault copy is deleted ONLY after the restored
            // file is verified visible in the gallery.
            val outcome = VaultMover.restoreDetailed(this, item.file)
            if (outcome.success) VaultLogic.deleteVaultFile(item.file)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                binding.vaultProgress.visibility = View.GONE
                refresh()
                if (outcome.success) {
                    Toast.makeText(
                        this,
                        getString(
                            R.string.vault_restored_to,
                            outcome.restoredPath.ifBlank { outcome.restoredName }
                        ),
                        Toast.LENGTH_LONG
                    ).show()
                } else {
                    AlertDialog.Builder(this)
                        .setTitle(R.string.vault_restore_failed_title)
                        .setMessage(
                            VaultLogic.restoreFailureMessageBn(outcome.failure)
                        )
                        .setPositiveButton(R.string.ok, null)
                        .show()
                }
            }
        }
    }

    private fun confirmDelete(item: VaultItem) {
        AlertDialog.Builder(this)
            .setTitle(R.string.vault_delete_title)
            .setMessage(getString(R.string.vault_delete_msg, item.displayName))
            .setPositiveButton(R.string.vault_delete) { _, _ ->
                VaultLogic.deleteVaultFile(item.file)
                refresh()
                Toast.makeText(this, R.string.vault_deleted, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    companion object {
        /** Settings PIN row: manage PIN after unlocking (never before). */
        const val EXTRA_MANAGE_PIN = "manage_pin"

        private val VIDEO_EXTENSIONS =
            setOf("mp4", "mkv", "webm", "mov", "avi", "3gp", "m4v", "ts", "flv", "wmv")
    }
}
