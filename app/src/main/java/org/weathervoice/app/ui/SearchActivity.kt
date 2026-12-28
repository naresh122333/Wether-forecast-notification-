package org.weathervoice.app.ui

import android.os.Bundle
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import org.json.JSONException
import org.weathervoice.app.R
import org.weathervoice.app.alerts.Scheduler
import org.weathervoice.app.core.GeoResult
import org.weathervoice.app.core.Place
import org.weathervoice.app.data.Locator
import org.weathervoice.app.data.Weather
import java.io.IOException
import java.util.UUID

class SearchActivity : BaseActivity() {
    private lateinit var input: EditText
    private lateinit var results: LinearLayout

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        screen(getString(R.string.add_place), back = true) {
            input = EditText(context).apply {
                id = R.id.search_field // lets Android keep the text when the phone is turned
                hint = getString(R.string.search_hint)
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
                imeOptions = EditorInfo.IME_ACTION_SEARCH
                textSize = 18f
                minHeight = dp(52)
                setTextColor(getColor(R.color.ink))
                setHintTextColor(getColor(R.color.ink_soft))
                setOnEditorActionListener { _, _, _ -> search(); true }
            }
            wide(input)
            wide(button(getString(R.string.search)) { search() })
            if (store.places().none { it.isCurrent }) {
                wide(button(getString(R.string.use_location), primary = false) { useLocation() })
            }
            results = column()
            addView(results)
        }
    }

    private fun search() {
        val query = input.text.toString()
        if (query.isBlank()) return
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(input.windowToken, 0)
        results.removeAllViews()
        results.wide(waiting())
        background({
            try {
                Weather.search(this, query, store.language)
            } catch (e: IOException) {
                null
            } catch (e: JSONException) {
                null
            }
        }) { found -> show(found) }
    }

    private fun show(found: List<GeoResult>?) {
        results.removeAllViews()
        if (found.isNullOrEmpty()) {
            results.wide(label(getString(if (found == null) R.string.network_error else R.string.no_results)))
            return
        }
        found.forEach { g ->
            results.card(onClick = { add(Place(UUID.randomUUID().toString(), g.name, g.lat, g.lon)) }) {
                addView(label(g.name, 17f, bold = true))
                if (g.region.isNotEmpty()) addView(label(g.region, 14f, soft = true))
            }
        }
    }

    private fun useLocation() {
        if (Locator.allowed(this)) addCurrent() else Setup.askLocation(this)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        if (code == Setup.LOCATION && Locator.allowed(this)) addCurrent()
    }

    /** The home screen then asks for "all the time" as its own step, as Android requires. */
    private fun addCurrent() {
        if (store.places().none { it.isCurrent }) {
            add(Place(UUID.randomUUID().toString(), "", Double.NaN, Double.NaN, isCurrent = true))
        }
    }

    private fun add(p: Place) {
        store.add(p)
        Scheduler.ensure(this)
        finish()
    }
}
