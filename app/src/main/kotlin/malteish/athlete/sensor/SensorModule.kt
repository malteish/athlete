package malteish.athlete.sensor

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
abstract class SensorModule {
    @Binds
    abstract fun memory(impl: PolarHeartRateSensor): H10Device

    @Binds
    abstract fun heartRateSensor(impl: PolarHeartRateSensor): HeartRateSensor
}
