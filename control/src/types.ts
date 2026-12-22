// What the catalog says about one setting.
export type Kind = 'switch' | 'slider' | 'stepper' | 'select' | 'text' | 'textarea' | 'shortcut' | 'shortcuts' | 'list' | 'color' | 'dict';
export type Source = 'niro' | 'island' | 'dock' | 'blur' | 'corners' | 'tile' | 'emoji';

export type Menu = 'Look' | 'Island' | 'Dock' | 'Windows' | 'Search';

export interface Item {
    id: string;
    menu: Menu;
    group: string;
    title: string;
    label?: string;          // the four used most: the short name they have in the panel
    was?: string;             // the title it had before: still found by it
    help: string;
    detail: string;
    kind: Kind;
    source: Source;
    key: string;
    type: string;            // the GVariant type of the key
    default: string;
    unit: string;
    path?: string[];         // a field inside a dictionary setting
    options?: {value: string | number; label: string}[];
    dynamic?: 'icon-themes';   // select: the choices are read from the computer when the panel opens (options holds the fixed first one)
    min?: number;
    max?: number;
    step?: number;
    digits?: number;
    count?: number;          // shortcuts: how many
    fields?: string[];       // dict: the fields of each shadow
    keys?: string[];         // dict: the settings that hold them
    advanced?: boolean;
    managed?: string;        // written by Look: the id of the Look item that owns it
    depends?: {id: string; op: 'on' | 'off' | 'eq' | 'ne'; value?: string; unverified?: boolean};
}
