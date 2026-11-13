# Room / Glance / WorkManager ship their own consumer rules.

# Glance maps receivers to widgets by class name; R8 otherwise merges the GlanceAppWidget
# subclasses into one class, so updating one widget kind re-renders every kind's widgets with it.
-keep class * extends androidx.glance.appwidget.GlanceAppWidget
