/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2024-2025 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.ui.main

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.Parcelable
import android.provider.MediaStore
import android.view.Menu
import android.view.ViewGroup
import androidx.activity.addCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.contract.ActivityResultContract
import org.fcitx.fcitx5.android.ui.common.SettingsUiActivity
import androidx.appcompat.graphics.drawable.DrawerArrowDrawable
import com.google.android.material.appbar.MaterialToolbar as Toolbar
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.lifecycle.lifecycleScope
import com.canhub.cropper.CropImageOptions
import com.canhub.cropper.CropImageView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.parcelize.IgnoredOnParcel
import kotlinx.parcelize.Parcelize
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.utils.item
import org.fcitx.fcitx5.android.utils.parcelable
import org.fcitx.fcitx5.android.utils.subMenu
import org.fcitx.fcitx5.android.utils.toast
import splitties.dimensions.dp
import splitties.resources.styledColor
import splitties.views.backgroundColor
import splitties.views.dsl.constraintlayout.below
import splitties.views.dsl.constraintlayout.bottomOfParent
import splitties.views.dsl.constraintlayout.centerHorizontally
import splitties.views.dsl.constraintlayout.constraintLayout
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.constraintlayout.topOfParent
import splitties.views.dsl.core.add
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.view
import splitties.views.dsl.core.wrapContent
import timber.log.Timber
import java.io.File

class CropImageActivity : SettingsUiActivity() {

    companion object {
        const val CROP_OPTIONS = "crop_options"
        const val CROP_RESULT = "crop_result"
    }

    sealed class CropOption : Parcelable {
        abstract val width: Int
        abstract val height: Int

        @Parcelize
        data class New(override val width: Int, override val height: Int) : CropOption()

        @Parcelize
        data class Edit(
            override val width: Int,
            override val height: Int,
            val sourceUri: Uri,
            val initialRect: Rect? = null,
            val initialRotation: Int = 0
        ) : CropOption()
    }

    sealed class CropResult : Parcelable {
        @Parcelize
        data object Fail : CropResult()

        @Parcelize
        data class Success(
            val rect: Rect,
            val rotation: Int,
            val file: File,
            val srcUri: Uri,
            val srcFile: File? = null
        ) : CropResult() {
            // TODO: find some way to transfer large Bitmap without writing to file
            @IgnoredOnParcel
            private var _bitmap: Bitmap? = null
            val bitmap: Bitmap
                get() {
                    _bitmap?.let { return it }
                    return BitmapFactory.decodeFile(file.path).also {
                        _bitmap = it
                        file.delete()
                    }
                }
        }
    }

    class CropContract : ActivityResultContract<CropOption, CropResult>() {
        override fun createIntent(context: Context, input: CropOption): Intent {
            return Intent(context, CropImageActivity::class.java).putExtra(CROP_OPTIONS, input)
        }

        override fun parseResult(resultCode: Int, intent: Intent?): CropResult {
            val result = intent?.parcelable<CropResult.Success>(CROP_RESULT)
            if (resultCode != RESULT_OK || result == null) {
                return CropResult.Fail
            }
            return result
        }
    }

    private lateinit var cropOption: CropOption

    private lateinit var root: ConstraintLayout
    private lateinit var toolbar: Toolbar
    private lateinit var cropView: CropImageView

    private lateinit var sourceImageUri: Uri
    private lateinit var imagePickerLauncher: ActivityResultLauncher<Intent>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cropOption = intent.parcelable<CropOption>(CROP_OPTIONS) ?: CropOption.New(1, 1)
        imagePickerLauncher =
            registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                val uri = result.data?.data
                if (result.resultCode != RESULT_OK || uri == null) {
                    setResult(RESULT_CANCELED)
                    finish()
                    return@registerForActivityResult
                }
                sourceImageUri = uri
                cropView.setImageUriAsync(uri)
            }
        setupRootView()
        setContentView(root)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        setupCropView(cropOption)
        onBackPressedDispatcher.addCallback {
            setResult(RESULT_CANCELED)
            finish()
        }
        toolbar.setNavigationOnClickListener {
            onBackPressedDispatcher.onBackPressed()
        }
    }

    private fun setupRootView() {
        toolbar = view(::Toolbar) {
            id = R.id.toolbar
            navigationIcon = DrawerArrowDrawable(context).apply { progress = 1f }
        }
        cropView = CropImageView(this)
        root = constraintLayout {
            add(toolbar, lParams(matchParent, wrapContent) {
                topOfParent()
                centerHorizontally()
            })
            add(cropView, lParams(matchParent) {
                below(toolbar)
                centerHorizontally()
                bottomOfParent()
            })
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        setupToolbarMenu(menu)
        return true
    }

    private fun setupToolbarMenu(menu: Menu) {
        val iconTint = styledColor(android.R.attr.colorControlNormal)
        menu.item(R.string.rotate, R.drawable.ic_baseline_rotate_right_24, iconTint, true) {
            cropView.rotateImage(90)
        }
        menu.subMenu(R.string.flip, R.drawable.ic_baseline_flip_24, iconTint, true) {
            item(R.string.flip_vertically) {
                cropView.flipImageVertically()
            }
            item(R.string.flip_horizontally) {
                cropView.flipImageHorizontally()
            }
        }
        menu.item(R.string.crop, R.drawable.ic_baseline_check_24, iconTint, true) {
            onCropImage()
        }
    }

    private fun setupCropView(option: CropOption) {
        cropView.setImageCropOptions(
            CropImageOptions(
                // CropImageView
                snapRadius = 0f,
                guidelines = CropImageView.Guidelines.ON_TOUCH,
                showProgressBar = true,
                progressBarColor = styledColor(android.R.attr.colorAccent),
                // CropOverlayView
                borderLineThickness = dp(1f),
                borderCornerOffset = 0f,
            )
        )
        cropView.setAspectRatio(option.width, option.height)
        when (option) {
            is CropOption.New -> {
                launchSystemImagePicker()
            }
            is CropOption.Edit -> {
                sourceImageUri = option.sourceUri
                // TODO: set cropRect and rotatedDegrees at the same time may not work as expected
                // maybe we need a better "CropView"
                cropView.setOnSetImageUriCompleteListener { view, _, _ ->
                    view.cropRect = option.initialRect
                    view.rotatedDegrees = option.initialRotation
                    cropView.setOnSetImageUriCompleteListener(null)
                }
                cropView.setImageUriAsync(option.sourceUri)
            }
        }
    }

    private fun launchSystemImagePicker() {
        val intent = Intent(Intent.ACTION_PICK).apply {
            setDataAndType(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image/*")
        }
        imagePickerLauncher.launch(intent)
    }

    private var cropping = false

    private fun onCropImage() {
        if (cropping) return
        cropping = true
        lifecycleScope.launch {
            var tempOutFile: File? = null
            var tempSrcFile: File? = null
            var delivered = false
            try {
                val bitmap = requireNotNull(cropView.getCroppedImage(
                    reqWidth = cropOption.width,
                    reqHeight = cropOption.height,
                    options = CropImageView.RequestSizeOptions.RESIZE_INSIDE,
                ))
                val rect = Rect(requireNotNull(cropView.cropRect))
                val rotation = cropView.rotatedDegrees
                val sourceUri = sourceImageUri
                withContext(Dispatchers.IO) {
                    val output = File.createTempFile("cropped", ".png", cacheDir)
                    tempOutFile = output
                    output.outputStream().use {
                        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) {
                            "Unable to encode cropped image"
                        }
                    }
                    var source: File? = null
                    tempSrcFile = runCatching {
                        val extension = contentResolver.getType(sourceUri)?.let {
                            android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(it)
                        }?.takeIf { it.isNotBlank() } ?: "img"
                        val input = contentResolver.openInputStream(sourceUri)
                            ?: if (sourceUri.scheme == "file") {
                                val srcPath = sourceUri.path ?: return@runCatching null
                                File(srcPath).inputStream()
                            } else null
                        input?.use { stream ->
                            val src = File.createTempFile("source", ".$extension", cacheDir)
                            source = src
                            src.outputStream().use { stream.copyTo(it) }
                            src.takeIf { it.length() > 0L }
                        }
                    }.getOrNull()
                    if (tempSrcFile == null) source?.delete()
                }
                // finish() can precede lifecycle destruction and cancellation of this scope.
                if (isFinishing || isDestroyed) return@launch
                val success = CropResult.Success(
                    rect = rect,
                    rotation = rotation,
                    file = requireNotNull(tempOutFile),
                    srcUri = sourceUri,
                    srcFile = tempSrcFile
                )
                setResult(RESULT_OK, Intent().putExtra(CROP_RESULT, success))
                delivered = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e("Exception when cropping image: ${e.stackTraceToString()}")
                toast(e)
                setResult(RESULT_CANCELED)
            } finally {
                if (!delivered) withContext(NonCancellable + Dispatchers.IO) {
                    tempOutFile?.delete()
                    tempSrcFile?.delete()
                }
            }
            finish()
        }
    }
}
