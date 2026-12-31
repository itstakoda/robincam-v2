package com.pureraw.cam

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Size
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.exifinterface.media.ExifInterface
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

data class DngItem(
    val id: Long,
    val uri: Uri,
    val name: String,
    val sizeBytes: Long,
    val dateAddedSec: Long,
    val width: Int,
    val height: Int
) {
    val isRaw: Boolean get() = name.endsWith(".dng", ignoreCase = true)
}

class GalleryActivity : AppCompatActivity() {

    private lateinit var recycler: RecyclerView
    private lateinit var tvEmpty: TextView
    private lateinit var tvTitle: TextView
    private lateinit var previewContainer: FrameLayout
    private lateinit var imgFullPreview: ImageView
    private lateinit var tvPreviewMeta: TextView
    private lateinit var btnBack: ImageButton
    private lateinit var btnInfo: ImageButton
    private lateinit var btnShare: ImageButton
    private lateinit var btnDelete: ImageButton

    private val items = mutableListOf<DngItem>()
    private val ioExecutor = Executors.newFixedThreadPool(2)
    private var selectedItem: DngItem? = null
    private lateinit var adapter: DngAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_gallery)

        recycler = findViewById(R.id.recyclerDng)
        tvEmpty = findViewById(R.id.tvEmptyGallery)
        tvTitle = findViewById(R.id.tvGalleryTitle)
        previewContainer = findViewById(R.id.previewContainer)
        imgFullPreview = findViewById(R.id.imgFullPreview)
        tvPreviewMeta = findViewById(R.id.tvPreviewMeta)
        btnBack = findViewById(R.id.btnGalleryBack)
        btnInfo = findViewById(R.id.btnInfoDng)
        btnShare = findViewById(R.id.btnShareDng)
        btnDelete = findViewById(R.id.btnDeleteDng)

        adapter = DngAdapter(items) { item -> openPreview(item) }
        recycler.layoutManager = GridLayoutManager(this, 3)
        recycler.adapter = adapter

        btnBack.setOnClickListener {
            if (previewContainer.visibility == View.VISIBLE) {
                closePreview()
            } else {
                finish()
            }
        }
        btnShare.setOnClickListener { shareSelected() }
        btnDelete.setOnClickListener { confirmDeleteSelected() }
        btnInfo.setOnClickListener { showSelectedInfoDialog() }

        loadDngList()
    }

    override fun onDestroy() {
        ioExecutor.shutdown()
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (previewContainer.visibility == View.VISIBLE) {
            closePreview()
        } else {
            super.onBackPressed()
        }
    }

    private fun loadDngList() {
        ioExecutor.execute {
            val loaded = mutableListOf<DngItem>()
            try {
                val projection = arrayOf(
                    MediaStore.Images.Media._ID,
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.SIZE,
                    MediaStore.MediaColumns.DATE_ADDED,
                    MediaStore.MediaColumns.WIDTH,
                    MediaStore.MediaColumns.HEIGHT,
                    MediaStore.MediaColumns.RELATIVE_PATH
                )
                val selection = "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? OR ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
                val selectionArgs = arrayOf("%PureRawCam%", "%ROBIN Camera%")
                val sort = "${MediaStore.MediaColumns.DATE_ADDED} DESC"
                contentResolver.query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    selection,
                    selectionArgs,
                    sort
                )?.use { c ->
                    val idCol = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                    val nameCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                    val sizeCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                    val dateCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
                    val wCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.WIDTH)
                    val hCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.HEIGHT)
                    while (c.moveToNext()) {
                        val id = c.getLong(idCol)
                        val name = c.getString(nameCol) ?: "photo"
                        val size = c.getLong(sizeCol)
                        val dateSec = c.getLong(dateCol)
                        val w = c.getInt(wCol)
                        val h = c.getInt(hCol)
                        val uri = Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id.toString())
                        loaded.add(DngItem(id, uri, name, size, dateSec, w, h))
                    }
                }
            } catch (_: Exception) {
            }

            runOnUiThread {
                items.clear()
                items.addAll(loaded)
                adapter.notifyDataSetChanged()
                tvEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
                if (previewContainer.visibility != View.VISIBLE) {
                    tvTitle.text = "Photos (${items.size})"
                }
            }
        }
    }

    private fun openPreview(item: DngItem) {
        selectedItem = item
        tvTitle.text = item.name
        previewContainer.visibility = View.VISIBLE
        btnInfo.visibility = View.VISIBLE
        btnShare.visibility = View.VISIBLE
        btnDelete.visibility = View.VISIBLE
        imgFullPreview.setImageResource(R.drawable.ic_photo)
        tvPreviewMeta.text = "Reading metadata..."

        ioExecutor.execute {
            val bm: Bitmap? = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    contentResolver.loadThumbnail(item.uri, Size(1280, 960), null)
                } else null
            } catch (_: Exception) {
                null
            }

            val meta = readExifSummary(item)
            runOnUiThread {
                if (selectedItem?.id == item.id) {
                    if (bm != null) {
                        imgFullPreview.setImageBitmap(bm)
                    }
                    tvPreviewMeta.text = meta
                }
            }
        }
    }

    private fun closePreview() {
        selectedItem = null
        previewContainer.visibility = View.GONE
        btnInfo.visibility = View.GONE
        btnShare.visibility = View.GONE
        btnDelete.visibility = View.GONE
        tvTitle.text = "Photos (${items.size})"
    }

    private fun readExifSummary(item: DngItem): String {
        val mb = String.format(Locale.US, "%.1f MB", item.sizeBytes / (1024.0 * 1024.0))
        val dateStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(item.dateAddedSec * 1000L))
        return try {
            contentResolver.openInputStream(item.uri)?.use { stream ->
                val exif = ExifInterface(stream)
                val iso = exif.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)
                    ?: exif.getAttribute(ExifInterface.TAG_ISO_SPEED_RATINGS) ?: "—"
                val exp = exif.getAttribute(ExifInterface.TAG_EXPOSURE_TIME)?.toDoubleOrNull()?.let { sec ->
                    if (sec >= 0.5) String.format(Locale.US, "%.1fs", sec)
                    else "1/${(1.0 / sec).toInt().coerceAtLeast(1)}s"
                } ?: "—"
                val fnum = exif.getAttribute(ExifInterface.TAG_F_NUMBER)?.let { "f/$it" } ?: "f/—"
                val focal = exif.getAttribute(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM)?.let { "${it}mm" }
                    ?: exif.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0).takeIf { it > 0 }?.let {
                        String.format(Locale.US, "%.1fmm", it)
                    } ?: "—"
                val desc = exif.getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION) ?: ""
                "$focal · $fnum · $exp · ISO $iso\n${item.width}×${item.height} · $mb · $dateStr\n$desc"
            } ?: "${item.width}×${item.height} · $mb · $dateStr"
        } catch (_: Exception) {
            "${item.width}×${item.height} · $mb · $dateStr"
        }
    }

    private fun showSelectedInfoDialog() {
        val item = selectedItem ?: return
        AlertDialog.Builder(this, androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
            .setTitle("File info")
            .setMessage(
                "File: ${item.name}\nPath: ${if (item.isRaw) "DCIM/PureRawCam" else "Pictures/ROBIN Camera"}/${item.name}\n\n${tvPreviewMeta.text}"
            )
            .setPositiveButton("OK", null)
            .show()
    }

    private fun shareSelected() {
        val item = selectedItem ?: return
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = if (item.isRaw) "image/x-adobe-dng" else "image/jpeg"
            putExtra(Intent.EXTRA_STREAM, item.uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(shareIntent, "Share photo"))
    }

    private fun confirmDeleteSelected() {
        val item = selectedItem ?: return
        AlertDialog.Builder(this, androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
            .setTitle("Delete photo?")
            .setMessage("Permanently remove ${item.name}?")
            .setPositiveButton("Delete") { _, _ ->
                try {
                    val deleted = contentResolver.delete(item.uri, null, null)
                    if (deleted > 0) {
                        Toast.makeText(this, "Deleted ${item.name}", Toast.LENGTH_SHORT).show()
                        closePreview()
                        loadDngList()
                    }
                } catch (e: Exception) {
                    Toast.makeText(this, "Cannot delete: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private inner class DngAdapter(
        private val data: List<DngItem>,
        private val onClick: (DngItem) -> Unit
    ) : RecyclerView.Adapter<DngAdapter.VH>() {

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val img: ImageView = v.findViewById(R.id.imgThumb)
            val badge: TextView = v.findViewById(R.id.tvBadge)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_dng_thumb, parent, false)
            return VH(v)
        }

        override fun getItemCount(): Int = data.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = data[position]
            val mb = String.format(Locale.US, "%.0fM", item.sizeBytes / (1024.0 * 1024.0))
            holder.badge.text = if (item.isRaw) "DNG · $mb" else "JPG · $mb"
            holder.img.tag = item.id
            holder.img.setImageResource(R.drawable.ic_photo)
            holder.itemView.setOnClickListener { onClick(item) }

            ioExecutor.execute {
                val bm = try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        contentResolver.loadThumbnail(item.uri, Size(256, 256), null)
                    } else null
                } catch (_: Exception) {
                    null
                }
                if (bm != null) {
                    runOnUiThread {
                        if (holder.img.tag == item.id) {
                            holder.img.setImageBitmap(bm)
                        }
                    }
                }
            }
        }
    }
}
