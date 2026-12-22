package dev.bryandebaun.visomega

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import dev.bryandebaun.visomega.v1.MealKind
import dev.bryandebaun.visomega.v1.ReadMealResponse
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.roundToInt

/** A photo ready to send. Making a new JPEG leaves the original's location and other details behind. */
class MealPhoto(val preview: Bitmap, val jpeg: ByteArray)

object Meals {
    /** The tracker photos are logged to, from the hub's trackers.json. */
    const val TRACKER = "food"

    /** Big enough to read a label's small print, small enough to cost a cent or two. */
    private const val LONG_EDGE = 1600

    /** The size that fits [LONG_EDGE] with the same shape. Never enlarges. */
    fun fit(width: Int, height: Int): Pair<Int, Int> {
        val scale = minOf(1.0, LONG_EDGE.toDouble() / maxOf(width, height))
        return (width * scale).roundToInt().coerceAtLeast(1) to (height * scale).roundToInt().coerceAtLeast(1)
    }

    fun total(perServing: Int, servings: Double): Int = (perServing * servings).roundToInt()

    fun load(context: Context, uri: Uri): MealPhoto {
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val (width, height) = fit(info.size.width, info.size.height)
            decoder.setTargetSize(width, height)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        val jpeg = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        return MealPhoto(bitmap, jpeg.toByteArray())
    }

    /** Where the camera app puts its photo. Always the same file, and deleted once it is loaded. */
    fun cameraFile(context: Context): File =
        File(context.cacheDir, "camera").apply { mkdirs() }.resolve("meal.jpg")

    fun cameraUri(context: Context): Uri =
        FileProvider.getUriForFile(context, "${context.packageName}.camera", cameraFile(context))
}

/** Take or pick a photo, let the hub read it, correct the numbers, then log them. */
@Composable
fun MealScreen(state: UiState, model: AppModel, onDone: () -> Unit) {
    val context = LocalContext.current
    val meal = state.meal
    var note by rememberSaveable { mutableStateOf("") }
    val close = {
        model.clearMeal()
        onDone()
    }
    BackHandler(onBack = close)

    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        if (taken) model.loadPhoto(Meals.cameraUri(context))
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) model.loadPhoto(uri)
    }

    Column(
        Modifier.safeDrawingPadding().imePadding().padding(20.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Food from a photo", style = MaterialTheme.typography.headlineMedium)
        meal.photo?.let {
            Image(it.preview.asImageBitmap(), "Your photo", Modifier.fillMaxWidth().heightIn(max = 280.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = !meal.reading, onClick = {
                runCatching { camera.launch(Meals.cameraUri(context)) }
                    .onFailure { model.say("No camera app was found.") }
            }) { Text("Take photo") }
            OutlinedButton(enabled = !meal.reading, onClick = {
                gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }) { Text("Choose photo") }
        }
        OutlinedTextField(
            value = note,
            onValueChange = { note = it.take(500) },
            label = { Text("Note (optional)") },
            placeholder = { Text("Ate half, cooked in butter…") },
            enabled = !meal.reading,
            modifier = Modifier.fillMaxWidth(),
        )
        Button(enabled = meal.photo != null && !meal.reading, onClick = { model.readMeal(note) }) {
            Text(if (meal.reading) "Reading…" else if (meal.result == null) "Read photo" else "Read again")
        }
        meal.problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        meal.result?.let { result ->
            if (result.kind == MealKind.MEAL_KIND_NONE) {
                Text("No meal found", style = MaterialTheme.typography.titleMedium)
                Text(result.basis)
            } else {
                Result(result, meal.id, saving = meal.saving) { name, calories, protein, eaten ->
                    model.saveMeal(name, calories, protein, eaten, onSaved = close)
                }
            }
        }
        TextButton(onClick = close) { Text("Cancel") }
        Text(
            "The hub sends the photo and note to Anthropic to be read. The hub keeps only the name and numbers you log.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun Result(
    result: ReadMealResponse,
    id: String,
    saving: Boolean,
    onSave: (String, Double, Double?, Meal) -> Unit,
) {
    val label = result.kind == MealKind.MEAL_KIND_LABEL
    // Keyed by the reading, so reading again replaces what was typed.
    var name by remember(id) { mutableStateOf(result.name.take(Foods.MAX_NAME)) }
    var servings by remember(id) { mutableStateOf(number(result.servings)) }
    var calories by remember(id) { mutableStateOf(Meals.total(result.calories, result.servings).toString()) }
    var protein by remember(id) { mutableStateOf(Meals.total(result.proteinG, result.servings).toString()) }
    var eaten by remember { mutableStateOf(Meal.now()) }

    NameField("Name", name) { name = it }
    MealChips(eaten) { eaten = it }
    Text(
        if (label) {
            "From the label: ${result.calories} kcal and ${result.proteinG} g protein a serving."
        } else {
            "Estimate: likely ${result.caloriesLow} to ${result.caloriesHigh} kcal."
        },
    )
    Text(result.basis, style = MaterialTheme.typography.bodySmall)
    if (label) {
        NumberField("Servings", servings) { typed ->
            servings = typed
            typed.toDoubleOrNull()?.takeIf(Entries::usable)?.let {
                calories = Meals.total(result.calories, it).toString()
                protein = Meals.total(result.proteinG, it).toString()
            }
        }
    }
    NumberField("Calories (kcal)", calories) { calories = it }
    NumberField("Protein (g)", protein) { protein = it }
    val kcal = calories.toDoubleOrNull()?.takeIf(Entries::usable)
    Button(enabled = kcal != null && name.isNotBlank() && !saving, onClick = {
        kcal?.let { onSave(name.trim(), it, protein.toDoubleOrNull()?.takeIf(Entries::usable), eaten) }
    }) { Text("Log it") }
}

@Composable
internal fun NumberField(label: String, value: String, onChange: (String) -> Unit) = OutlinedTextField(
    value = value,
    onValueChange = onChange,
    label = { Text(label) },
    singleLine = true,
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
)
