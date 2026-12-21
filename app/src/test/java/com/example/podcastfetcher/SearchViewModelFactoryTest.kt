package com.example.podcastfetcher

import androidx.activity.ComponentActivity
import androidx.lifecycle.SavedStateViewModelFactory
import androidx.lifecycle.ViewModelProvider
import com.example.podcastfetcher.ui.search.SearchViewModel
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * How the NavHost really builds the search screen's ViewModel: the search destination in
 * MainActivity calls `viewModel()` with no explicit factory, so SearchViewModel comes from the
 * NavBackStackEntry's defaultViewModelProviderFactory — a SavedStateViewModelFactory, which is
 * the exact factory class constructed here from an activity.
 *
 * SavedStateViewModelFactory first looks for an (Application, SavedStateHandle) constructor and,
 * when it finds none, falls back to AndroidViewModelFactory, which requires a plain
 * (Application) constructor. Kotlin only generates that overload when every constructor
 * parameter has a default value or via @JvmOverloads; if neither is present the factory throws
 * "Cannot create an instance of …" the moment the user presses "Search podcasts" — before any
 * network request is made. This test pins that the nav host's construction path works.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SearchViewModelFactoryTest {

    @Test
    fun `the default ViewModel factory can construct SearchViewModel like the nav host`() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val factory = SavedStateViewModelFactory(activity.application, activity)

        val viewModel = ViewModelProvider(activity, factory)[SearchViewModel::class.java]

        assertNotNull("The nav host must be able to build the search screen's ViewModel", viewModel)
    }
}
