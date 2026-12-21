package dev.bryandebaun.visomega

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.bryandebaun.visomega.v1.Fact

/** The comparisons the TV takes turns showing, all at once, and with the ones kept off it. */
@Composable
fun Comparisons(facts: List<Fact>) {
    if (facts.isEmpty()) return
    Text("How you compare", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            for (fact in facts) {
                Column {
                    Text("vs. ${fact.versus}", style = MaterialTheme.typography.labelMedium)
                    Text(fact.headline, style = MaterialTheme.typography.titleLarge)
                    Text(fact.text, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        fact.source,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
