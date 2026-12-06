package app.keysagain.scoring.di

import app.keysagain.model.FingeringGenerator
import app.keysagain.model.ScoringEngine
import app.keysagain.scoring.DefaultScoringEngine
import app.keysagain.scoring.fingering.DpFingeringGenerator
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** Real bindings for the scoring contracts (workstream 3). */
@Module
@InstallIn(SingletonComponent::class)
abstract class ScoringModule {
    @Binds abstract fun scoringEngine(impl: DefaultScoringEngine): ScoringEngine
    @Binds abstract fun fingeringGenerator(impl: DpFingeringGenerator): FingeringGenerator
}
