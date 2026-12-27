package dev.bryandebaun.visomega

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.bryandebaun.visomega.v1.Entry
import dev.bryandebaun.visomega.v1.Food
import dev.bryandebaun.visomega.v1.food
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** Foods logged before. Plain functions, so they can be tested. */
object Foods {
    /** The longest name the hub takes. */
    const val MAX_NAME = 80

    /** Above this many, the list gets a search box. */
    const val SEARCH_ABOVE = 8

    /** Metric id to amount for [servings] of a food. Leaves out what the hub would refuse. */
    fun amounts(food: Food, servings: Double): List<Pair<String, Double>> =
        listOf("calories" to food.calories, "protein" to food.proteinG)
            .map { (metric, each) -> metric to Math.round(each * servings * 10) / 10.0 }
            .filter { (_, value) -> Entries.usable(value) }

    /** "310 kcal · 14 g protein" */
    fun describe(food: Food, servings: Double = 1.0): String =
        amounts(food, servings).joinToString(" · ") { (metric, value) ->
            if (metric == "calories") "${number(value)} kcal" else "${number(value)} g protein"
        }

    /** One line for each food today, such as "Eggs × 2: 280 kcal". [entries] are newest first. */
    fun eaten(entries: List<Entry>): List<String> =
        entries.asReversed()
            .filter { it.trackerId == Meals.TRACKER && it.metricId == "calories" && it.foodName.isNotEmpty() }
            .groupBy { it.foodId }
            .values.map { same ->
                val count = same.sumOf { it.servings }
                val times = if (count == 1.0) "" else " × ${amount(count)}"
                "${same.first().foodName}$times: ${number(same.sumOf { it.value })} kcal"
            }

    /** How many, with up to two decimals, so a quarter doesn't show as 0.3. */
    fun amount(value: Double): String = "%.2f".format(value).trimEnd('0').trimEnd('.', ',')
}

/** Pick something eaten before, say how much, and log it with the same numbers as last time. */
@Composable
fun FoodsScreen(state: UiState, model: AppModel, day: LocalDate? = null, onDone: () -> Unit) {
    var search by rememberSaveable { mutableStateOf("") }
    var logging by remember { mutableStateOf<Food?>(null) }
    var editing by remember { mutableStateOf<Food?>(null) }
    BackHandler(onBack = onDone)
    LaunchedEffect(Unit) { model.loadFoods() }

    val foods = state.foods
    Column(
        Modifier.safeDrawingPadding().imePadding().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Eat it again", style = MaterialTheme.typography.headlineMedium)
        day?.let { Text("For ${it.format(java.time.format.DateTimeFormatter.ofPattern("EEEE, MMM d"))}, at a time you pick.") }
        if (foods == null) {
            Text(state.foodsProblem ?: "Loading…")
        } else if (foods.isEmpty()) {
            Text("Nothing here yet. Foods you log from a photo, or with a name, show up here.")
        } else {
            if (foods.size > Foods.SEARCH_ABOVE) {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    label = { Text("Search") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(foods.filter { it.name.contains(search.trim(), ignoreCase = true) }, key = { it.id }) { food ->
                    Card(onClick = { logging = food }, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp)) {
                            Text(food.name, style = MaterialTheme.typography.titleMedium)
                            Text(Foods.describe(food), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
        TextButton(onClick = onDone) { Text("Back") }
    }

    logging?.let { food ->
        AgainDialog(
            food,
            day,
            saving = state.foodSaving,
            onDismiss = { logging = null },
            onEdit = {
                logging = null
                editing = food
            },
            onLog = { id, servings, meal, at -> model.logFood(id, food, servings, meal, at, onSaved = onDone) },
        )
    }
    editing?.let { food ->
        EditDialog(
            food,
            saving = state.foodSaving,
            onDismiss = { editing = null },
            onSave = { model.saveFood(it) { editing = null } },
            onRemove = { model.removeFood(food) { editing = null } },
        )
    }
}

@Composable
private fun AgainDialog(
    food: Food,
    day: LocalDate?,
    saving: Boolean,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
    onLog: (id: String, servings: Double, meal: Meal, at: Instant) -> Unit,
) {
    var picked by remember { mutableStateOf<Instant?>(null) }
    // Names this helping, so tapping Log again after a failure counts once.
    val id = remember { UUID.randomUUID().toString() }
    var typed by remember { mutableStateOf("1") }
    var meal by remember { mutableStateOf(Meal.now()) }
    val servings = typed.toDoubleOrNull()?.takeIf(Entries::usable)
    val ready = servings != null && Foods.amounts(food, servings).any { it.first == "calories" } &&
        picked?.isAfter(Instant.now()) != true
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(food.name) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                MealChips(meal) { meal = it }
                if (day != null) key(meal) { TimeOnDay(day, meal.usual) { picked = it } }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (choice in listOf("0.5", "1", "2")) {
                        FilterChip(typed == choice, onClick = { typed = choice }, label = { Text(choice) })
                    }
                }
                NumberField("How many", typed) { typed = it }
                Text(if (servings == null) "Type a number above zero." else Foods.describe(food, servings))
                Text("1 is what you logged the first time.", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(enabled = ready && !saving, onClick = { servings?.let { onLog(id, it, meal, picked ?: Instant.now()) } }) { Text("Log") }
        },
        dismissButton = {
            TextButton(onClick = onEdit) { Text("Edit") }
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun EditDialog(
    old: Food,
    saving: Boolean,
    onDismiss: () -> Unit,
    onSave: (Food) -> Unit,
    onRemove: () -> Unit,
) {
    var name by remember { mutableStateOf(old.name) }
    var calories by remember { mutableStateOf(number(old.calories)) }
    var protein by remember { mutableStateOf(number(old.proteinG)) }
    val kcal = calories.toDoubleOrNull()?.takeIf(Entries::usable)
    val grams = if (protein.isBlank()) 0.0 else protein.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit food") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                NameField("Name", name) { name = it }
                NumberField("Calories (kcal)", calories) { calories = it }
                NumberField("Protein (g)", protein) { protein = it }
                Text("Days you already logged keep their numbers.", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank() && kcal != null && grams != null && !saving, onClick = {
                if (kcal != null && grams != null) {
                    onSave(
                        food {
                            id = old.id
                            this.name = name.trim()
                            this.calories = kcal
                            proteinG = grams
                        },
                    )
                }
            }) { Text("Save") }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = onRemove) {
                Text("Remove", color = MaterialTheme.colorScheme.error)
            }
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
internal fun NameField(label: String, value: String, onChange: (String) -> Unit) = OutlinedTextField(
    value = value,
    onValueChange = { onChange(it.take(Foods.MAX_NAME)) },
    label = { Text(label) },
    singleLine = true,
)
