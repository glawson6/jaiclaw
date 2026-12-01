---
name: weather
description: Look up the current weather for a city using the Open-Meteo API.
requiredBins: [curl]
---
# Weather

```bash
curl -s "https://api.open-meteo.com/v1/forecast?latitude=51.5&longitude=-0.1&current_weather=true"
```

Report temperature and wind. Ask the user for a city if none was given.
