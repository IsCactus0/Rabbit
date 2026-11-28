# `Rabbit` Notice
`Rabbit` is licensed under the [`Apache License 2.0`](LICENSE 'The Rabbit license'). This repository also contains the third-party material listed below, which keeps its own license.

## Contents
1. [`Copyright`](#copyright)
2. [`Zain Typeface`](#zain-typeface)
3. [`Food Standards Australia New Zealand Data`](#food-standards-australia-new-zealand-data)
4. [`Open Food Facts Data`](#open-food-facts-data)

## Copyright
Copyright © 2026 Isaac Jasper (This Way Up Software)

## Zain Typeface
The [`Zain`](https://github.com/googlefonts/zain 'Zain GitHub repository') typeface used by the `Rabbit` Android app is licensed under the [`SIL Open Font License 1.1`](android/Rabbit/app/src/main/assets/licenses/OFL-Zain.txt 'The Zain copy of the Open Font License').
* Copyright © 2024 The Zain Project Authors.
* Files: `android/Rabbit/app/src/main/res/font/zain_*.ttf`

## Food Standards Australia New Zealand Data
The `Rabbit.Api` tests use small extracts of [`AUSNUT 2023`](https://www.foodstandards.gov.au/science-data/food-nutrient-databases/ausnut/data-files 'AUSNUT 2023 data files') and the [`Australian Food Composition Database`](https://www.foodstandards.gov.au/science-data/food-nutrient-databases/afcd/data-files 'AFCD data files') (AFCD) Release 3, along with copies of their download pages. Both are published by [`Food Standards Australia New Zealand`](https://www.foodstandards.gov.au 'Official FSANZ website') and licensed under the [`Creative Commons Attribution 4.0`](https://creativecommons.org/licenses/by/4.0/ 'CC BY 4.0 license') license.
* Files:
  * `backend/Rabbit.Api.Tests/Fixtures/AUSNUT 2023 - *.xlsx`
  * `backend/Rabbit.Api.Tests/Fixtures/Variants/AUSNUT 2023 - *.xlsx`
  * `backend/Rabbit.Api.Tests/Fixtures/AFCD Release 3 - *.xlsx`
  * `backend/Rabbit.Api.Tests/Fixtures/ausnut-data-files.html`
  * `backend/Rabbit.Api.Tests/Fixtures/afcd-data-files.html`

> [!NOTE]
> Some fixture files were reduced or altered for testing. `Rabbit` is not endorsed by Food Standards Australia New Zealand.

## Open Food Facts Data
The `Rabbit.Api` tests include product records from [`Open Food Facts`](https://world.openfoodfacts.org 'Official Open Food Facts website').
* © Open Food Facts contributors.
* The Open Food Facts database is licensed under the [`Open Database License`](https://opendatacommons.org/licenses/odbl/1.0/ 'ODbL 1.0 license').
* Individual contents of the database are licensed under the [`Database Contents License`](https://opendatacommons.org/licenses/dbcl/1.0/ 'DbCL 1.0 license').
* Files: `backend/Rabbit.Api.Tests/Fixtures/OpenFoodFacts/*.json`