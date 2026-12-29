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
            input = textField("", R.string.search_hint).apply {
                id = R.id.search_field // lets Android keep the text when the phone is turned
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
                imeOptions = EditorInfo.IME_ACTION_SEARCH
                minHeight = dp(56)
                compoundDrawablePadding = dp(10)
                setCompoundDrawablesRelative(tinted(R.drawable.ic_search, R.color.ink_soft, 22), null, null, null)
                setOnEditorActionListener { _, _, _ -> search(); true }
            }
            wide(input, top = 4)
            wide(button(getString(R.string.search), R.drawable.ic_search) { search() })
            if (store.places().none { it.isCurrent }) {
                wide(button(getString(R.string.use_location), R.drawable.ic_locate, primary = false) { useLocation() })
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
            results.note(getString(if (found == null) R.string.network_error else R.string.no_results), R.drawable.ic_help)
            return
        }
        found.forEach { g ->
            results.card(onClick = { add(Place(UUID.randomUUID().toString(), g.name, g.lat, g.lon)) }) {
                addView(row {
                    addView(badge(R.drawable.ic_place))
                    addView(column {
                        addView(label(g.name, 17f, bold = true))
                        if (g.region.isNotEmpty()) addView(label(g.region, 14f, soft = true))
                    }, weight())
                    space(12)
                    addView(icon(R.drawable.ic_add))
                })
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
