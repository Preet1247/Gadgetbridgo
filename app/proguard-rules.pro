# WearBridge release rules. Libraries (Room, DataStore, Compose, coroutines) ship their own consumer rules.

# Keep class names in crash stack traces readable; obfuscation offers no privacy benefit for an
# open-source app.
-dontobfuscate
