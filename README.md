<div align="center">
  <picture>
      <source media="(prefers-color-scheme: dark)" srcset="docs/images/rabbit_light.svg">
      <source media="(prefers-color-scheme: light)" srcset="docs/images/rabbit_dark.svg">
      <img src="docs/images/rabbit_dark.svg" alt="Rabbit" width="128">
    </picture>
</div>

# `Rabbit`
A personal health-data project that brings glucose, activity, sleep, heart-rate, food and insulin records from my own devices together in one place. `Rabbit` is made up of an Android app built with [`Jetpack Compose`](https://developer.android.com/compose 'Jetpack Compose website') and an [`ASP.NET Core`](https://dotnet.microsoft.com/apps/aspnet 'ASP.NET Core website') server. The primary focus of `Rabbit` is to explore the relationships in data and experiment with glucose forecasting.

<div align="center">
  <picture>
      <img src="docs/images/app.png" alt="Rabbit App">
    </picture>
</div>

> [!IMPORTANT]
> `Rabbit` is not a medical device and must not be used to make treatment decisions.  
> It never controls an insulin pump or any other medical hardware, and its glucose forecasts are experimental.

[![ko-fi](https://ko-fi.com/img/githubbutton_sm.svg)](https://ko-fi.com/P8S621PK82)  

## Contents
1. [`Features`](#features)
2. [`Structure`](#structure)
3. [`Data Sources`](#data-sources)
4. [`License`](#license)
5. [`Links`](#links)

## Features
* Collects heart rate, steps, sleep, exercise, and hydration from a Galaxy Watch through [`Health Connect`](https://developer.android.com/health-and-fitness/guides/health-connect 'Health Connect developer guide').
* Collects glucose from a FreeStyle Libre 3+ every few minutes, and imports historical LibreView exports.
* Logs meals, insulin, water, ketones, mood and illness, with a food catalogue of ingredients and recipes.
* Searches the Australian Food Database (AUSNUT 2023 and AFCD), looks up barcodes through [`Open Food Facts`](https://world.openfoodfacts.org 'Official Open Food Facts website'), and reads nutrition panels with on-device text recognition.
* Analyses glucose after meals, and compares meals of the same food.
* Records experimental glucose forecasts in the background and checks them against what actually happened, without ever acting on them.
* Uploads to and restores from a private server, with nightly, integrity-checked backups.

> [!NOTE]\
> `Rabbit` is a hobby project built around my personal devices and home server.  
> It is still under development and isn't set up for anyone else to run as it is.

## Structure
| Folder | Description |
|---|---|
| [`android/Rabbit`](android/Rabbit) | The Android app (Kotlin, Jetpack Compose, Room, WorkManager). |
| [`backend/Rabbit.Api`](backend/Rabbit.Api) | The server (ASP.NET Core, EF Core, SQLite): uploads, glucose collection, reference food data, backups, forecasts and meal analytics. |
| [`backend/Rabbit.Api.Tests`](backend/Rabbit.Api.Tests) | xUnit tests for the server. |
| [`backend/Rabbit.Monitor`](backend/Rabbit.Monitor) | A small read-only dashboard for the server. |
| [`backend/deploy`](backend/deploy) | PowerShell scripts that deploy to an Ubuntu server, and the Monitor's systemd unit. |

## Data Sources
* A Galaxy Watch, through Samsung Health and Health Connect.
* A FreeStyle Libre 3+, through LibreLinkUp (an unofficial API) and LibreView exports.
* [`AUSNUT 2023`](https://www.foodstandards.gov.au/science-data/food-nutrient-databases/ausnut/data-files 'AUSNUT 2023 data files') and [`AFCD Release 3`](https://www.foodstandards.gov.au/science-data/food-nutrient-databases/afcd/data-files 'AFCD data files') from Food Standards Australia New Zealand, which the server downloads itself.
* [`Open Food Facts`](https://world.openfoodfacts.org 'Official Open Food Facts website'), for barcode lookups.

> [!NOTE]
> This repository holds no personal health data, databases, credentials or downloaded reference data. `Rabbit` is not affiliated with or endorsed by Abbott, Samsung, Google, Food Standards Australia New Zealand or Open Food Facts, and product names are trademarks of their owners.

## License
Copyright © 2026 Isaac Jasper (This Way Up Software)\
`Rabbit` is under the Apache License 2.0. For more information see [`LICENSE`](LICENSE).\
Third-party material in this repository keeps its own license; see [`NOTICE.md`](NOTICE.md) for details. The following third-party libraries used by `Rabbit` use the following licenses:
* [`Android Jetpack`](https://developer.android.com/jetpack/androidx 'AndroidX overview') libraries (Compose, Room, WorkManager, CameraX and the Health Connect client) and [`OkHttp`](https://github.com/square/okhttp 'OkHttp GitHub repository') are licensed under the Apache License 2.0.
* [`ML Kit`](https://developers.google.com/ml-kit 'ML Kit website'), used for barcode and text recognition, is provided under Google's ML Kit Terms of Service.
* [`ASP.NET Core`](https://github.com/dotnet/aspnetcore 'ASP.NET Core GitHub repository') and [`Entity Framework Core`](https://github.com/dotnet/efcore 'EF Core GitHub repository') are licensed under the MIT license.
* [`xUnit.net`](https://github.com/xunit/xunit 'xUnit.net GitHub repository') is licensed under the Apache License 2.0.

## Links
* The [`Health Connect`](https://developer.android.com/health-and-fitness/guides/health-connect 'Health Connect developer guide') developer guide.
* The official [`Food Standards Australia New Zealand`](https://www.foodstandards.gov.au 'Official FSANZ website') website.
* The official [`Open Food Facts`](https://world.openfoodfacts.org 'Official Open Food Facts website') website.

<br/>
<p align="center"><a href="https://github.com/IsCactus0/Rabbit/actions/workflows/ci.yml"><img src="https://github.com/IsCactus0/Rabbit/actions/workflows/ci.yml/badge.svg" alt="CI"></a></p>
