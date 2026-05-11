create table if not exists merge_recipes (
  from_item varchar(64) primary key,
  to_item varchar(64) null
);

create table if not exists item_assets (
  item_level varchar(64) primary key,
  image_path text null,
  display_name text null
);

insert into item_assets(item_level, image_path, display_name) values
  ('CHOCOLATE', 'src/assets/choco.png', 'Шоколад'),
  ('COOKIE', 'src/assets/cock.png', 'Печенье'),
  ('APPLE', null, 'Яблоко'),
  ('ORANGE', null, 'Апельсин'),
  ('PEAR', null, 'Груша'),
  ('WATERMELON', null, 'Арбуз'),
  ('TEAPOT', null, 'Чайник')
on conflict (item_level) do nothing;
